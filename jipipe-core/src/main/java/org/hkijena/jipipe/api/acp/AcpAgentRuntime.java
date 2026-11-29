package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.slf4j.Logger;
import org.hkijena.jipipe.api.run.JIPipeQueuedRunnableExecutor;
import org.hkijena.jipipe.api.run.JIPipeRunnable;
import org.hkijena.jipipe.plugins.automation.settings.MCPApplicationSettings;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * The per-project-workbench runtime of the ACP client: one shared
 * {@link AcpConnectionManager} (the agent processes) plus one
 * {@link AcpSessionManager} (the sessions on those processes), created lazily
 * on first use.
 * <p>
 * The runtime owns the two resolvers the session manager needs:
 * <ul>
 * <li>the <b>config resolver</b> maps a record's {@code acp:agent:<id>} launch
 * config id to its {@link AcpLaunchConfig} (the catalog's
 * {@link AcpAgentInstaller#launchConfigFor} for binary agents, using the
 * installed command resolved from the JIPipe user dir). It reads the agent
 * catalog CACHE ONLY (never the network): a missing or empty cache makes the
 * resolution fail with a clear "open the AI settings to load the catalog"
 * message rather than fetching inside the restore-ladder job.</li>
 * <li>the <b>session root provider</b> maps a launch config id to the
 * transcript root directory, which is the project folder (the user-visible
 * work directory of an open project, or the project's temporary base for
 * untitled ones). This is also the cwd of new sessions and the provisioning
 * target; see {@link AcpAgentContextDirectories} - never the JIPX workspace
 * folder.</li>
 * </ul>
 * <p>
 * The runtime is engine-level (no Swing): it is created by the UI layer when
 * a project workbench is built and disposed with it, so every project window
 * owns its own agent processes and sessions (sessions are per project, the
 * records live in the project model).
 * <p>
 * The config cache is a simple memoization of RESOLVED configs (they are
 * immutable once built). A failed resolution (null) is NOT memoized: the
 * concurrent map cannot cache nulls, and re-resolving a missing agent is
 * cheap (one catalog file read, no network) and only happens at session
 * open time. The cache is a {@link ConcurrentHashMap}: it is written from
 * the runtime's executor thread (a session open resolving its config) and
 * the EDT (the picker invalidating a config after an install).
 */
public final class AcpAgentRuntime {

    private static final Logger logger = LoggerFactory.getLogger(AcpAgentRuntime.class);

    private final Path userDir;
    private final Supplier<Path> cwdSupplier;

    private final AcpConnectionManager connections;
    private final AcpSessionManager sessions;

    /**
     * A dedicated executor for the blocking ACP jobs (the restore-ladder open
     * and the prompt turns). The global {@code JIPipeQueuedRunnableExecutor}
     * instance is single-worker and drives pipeline runs; a long agent turn
     * must not starve it, so the AI jobs run on their own queue (the same
     * pattern the publish assistant uses for its runs).
     */
    private final JIPipeQueuedRunnableExecutor aiExecutor =
            new JIPipeQueuedRunnableExecutor("ACP client");

    /** launchConfigId -> the resolved launch config (immutable once built). */
    private final Map<String, AcpLaunchConfig> configCache = new ConcurrentHashMap<>();

    /**
     * The lazy agent icon cache: fetches agent icons and pre-resizes them
     * into the standard JIPipe sizes under {@code ai/acp-icons} in the user
     * dir. Created on first use (it is only needed when a list with icons is
     * built).
     */
    private AcpAgentIconCache iconCache;

    /**
     * @param userDir     the JIPipe user directory (catalog cache + installs live under it)
     * @param cwdSupplier resolves the project folder for NEW sessions (the
     *                    context directory, see
     *                    {@link AcpAgentContextDirectories#contextDirectory}:
     *                    the user-visible directory holding the project file
     *                    and the user's data - NEVER the JIPX workspace
     *                    folder, which is internal data the agent cannot
     *                    use). A supplier so the directory follows the project
     *                    across save-as / work-directory changes; an existing
     *                    session record keeps the cwd it was created with.
     */
    public AcpAgentRuntime(Path userDir, Supplier<Path> cwdSupplier) {
        this(userDir, cwdSupplier, Map::of);
    }

    /**
     * @param userDir           the JIPipe user directory (catalog cache + installs live under it)
     * @param cwdSupplier       resolves the project folder for NEW sessions (see
     *                          {@link #AcpAgentRuntime(Path, Supplier)})
     * @param userPathsSupplier resolves the project's named user paths
     *                          ({@link AcpAgentContextDirectories#namedUserPaths})
     *                          for the agent context provisioning
     */
    public AcpAgentRuntime(Path userDir, Supplier<Path> cwdSupplier, Supplier<Map<String, Path>> userPathsSupplier) {
        this.userDir = Objects.requireNonNull(userDir, "userDir");
        this.cwdSupplier = Objects.requireNonNull(cwdSupplier, "cwdSupplier");
        this.connections = new AcpConnectionManager();
        this.sessions = new AcpSessionManager(
                connections,
                this::resolveConfig,
                configId -> cwdSupplier.get(),
                this::discoverMcpServers,
                userPathsSupplier);
        // Backstop for orderly JVM exit: if the workbench that owns this
        // runtime is not disposed first (an exit path that bypasses window
        // teardown), the shutdown hook still shuts the agent connections down.
        // Registered once per runtime (the constructor runs once). The hook is
        // idempotent with the workbench dispose path: AcpConnectionManager
        // .shutdownAll / AcpConnection.close are once-only (a closed or
        // already-FAILED connection is skipped), so running the hook after the
        // dispose is a no-op, and the two cannot deadlock (shutdownAll does not
        // take any lock the dispose holds). NOTE: this covers orderly exits only.
        // JIPipe exits through Runtime.halt(), which SKIPS shutdown hooks, and a
        // SIGKILL never runs them either: in both cases the child agents are
        // left to their stdin-EOF behavior (a well-behaved ACP agent exits when
        // its stdin closes, which happens when the JVM process is gone).
        Runtime.getRuntime().addShutdownHook(new Thread(this::shutdownConnectionsOnExit,
                "ACP shutdown hook"));
    }

    /**
     * The shutdown-hook body: shuts the agent connections down so an orderly
     * exit that bypassed the workbench dispose does not orphan the spawned
     * agent CLIs. Bounded by the SDK's close semantics (idempotent, once-only).
     */
    private void shutdownConnectionsOnExit() {
        try {
            connections.shutdownAll();
        } catch (Throwable e) {
            logger.warn("ACP shutdown hook failed to close connections: {}", e.toString(), e);
        }
    }

    /**
     * @return the project's current working directory, resolved through the
     *         supplier and normalized to an absolute path.
     */
    public Path cwd() {
        return cwdSupplier.get();
    }

    /**
     * @return the shared connection manager (one connection per launch config)
     */
    public AcpConnectionManager getConnections() {
        return connections;
    }

    /**
     * @return the session manager (the panel's update sink + the open/close owner)
     */
    public AcpSessionManager getSessions() {
        return sessions;
    }

    /**
     * @return the dedicated executor the blocking ACP jobs (open, prompt) run
     *         on, so a long agent turn does not starve the global runnable
     *         queue that drives pipeline runs
     */
    public JIPipeQueuedRunnableExecutor getExecutor() {
        return aiExecutor;
    }

    /**
     * @return the shared {@link AcpAgentIconCache} of this runtime, created
     *         lazily on first use. It caches the agent icons under the user
     *         dir ({@code ai/acp-icons}) and fetches them on this runtime's
     *         "ACP client" executor: the cache takes a plain
     *         {@link java.util.concurrent.Executor}, and this adapter wraps
     *         every icon task in a {@link JIPipeRunnable} (fresh UUID and
     *         progress info, the same shape as the picker's catalog fetch
     *         job) so the queue can report and cancel it.
     */
    public synchronized AcpAgentIconCache getIconCache() {
        if (iconCache == null) {
            iconCache = new AcpAgentIconCache(userDir, this::enqueueIconJob);
        }
        return iconCache;
    }

    /**
     * Enqueues one icon-cache task on the AI executor, wrapped in a
     * {@link JIPipeRunnable} with the task label "Fetching agent icon".
     */
    private void enqueueIconJob(Runnable runnable) {
        JIPipeRunnable job = new JIPipeRunnable() {
            private final UUID uuid = UUID.randomUUID();
            private JIPipeProgressInfo progressInfo = new JIPipeProgressInfo();

            @Override
            public UUID getRunUUID() {
                return uuid;
            }

            @Override
            public JIPipeProgressInfo getProgressInfo() {
                return progressInfo;
            }

            @Override
            public String getTaskLabel() {
                return "Fetching agent icon";
            }

            @Override
            public void setProgressInfo(JIPipeProgressInfo progressInfo) {
                this.progressInfo = progressInfo;
            }

            @Override
            public void run() {
                runnable.run();
            }
        };
        aiExecutor.enqueue(job);
    }

    /**
     * Resolves a launch config id to its launch config. Catalog ids follow
     * the {@link AcpAgentInstaller#LAUNCH_CONFIG_ID_PREFIX} pattern and are
     * resolved through the catalog, cache-ONLY (the catalog cache file is read
     * and parsed, never fetched: a missing or empty cache means the agent is
     * unknown and the resolution fails with a clear message, so the
     * session-open job never does a 15 s HTTP fetch on the executor thread).
     * Any other id is null (no launch config registered for it).
     *
     * @param launchConfigId the id to resolve, may be null
     * @return the launch config, or null
     */
    public AcpLaunchConfig resolveConfig(String launchConfigId) {
        if (launchConfigId == null) {
            return null;
        }
        return configCache.computeIfAbsent(launchConfigId, this::resolveConfigFresh);
    }

    /**
     * @return the JIPipe user directory this runtime's installs and cache live under
     */
    public Path getUserDir() {
        return userDir;
    }

    /**
     * Invalidates the cached launch config of one launch config id: after a
     * binary agent is installed, the previously resolved null config must not
     * be memoized forever (the picker resolves launch configs per row, and a
     * row that was "Not installed" becomes "Start"able only when this cache
     * entry is dropped).
     *
     * @param launchConfigId the id to invalidate
     */
    public void invalidateConfig(String launchConfigId) {
        if (launchConfigId != null) {
            configCache.remove(launchConfigId);
        }
    }

    /**
     * Resolves the launch config for one catalog entry, using the installed
     * command for binary agents.
     *
     * @param entry the catalog entry
     * @return the launch config, or null when the entry has no usable
     *         distribution (binary not installed, or a package distribution
     *         whose CLI - Node/uv - is missing)
     */
    public AcpLaunchConfig launchConfigFor(AcpAgentCatalogEntry entry) {
        if (entry == null) {
            return null;
        }
        // The installed gate: users install agents through the settings
        // screen, and only installed agents are startable. Without this,
        // launchConfigFor resolved an npx/uvx config whenever the launcher
        // existed, which offered every catalog agent (picker, last-agent
        // shortcut, session restore) although nothing was installed.
        if (!isInstalled(entry)) {
            return null;
        }
        return AcpAgentInstaller.launchConfigFor(entry, installedCommand(entry));
    }

    /**
     * @return whether a catalog entry has an install distribution this machine
     *         can use (a binary for the current platform, or a package
     *         distribution whose launcher - npx/uvx - is resolvable), i.e.
     *         the "Install" action is available
     */
    public boolean isInstallable(AcpAgentCatalogEntry entry) {
        if (entry == null) {
            return false;
        }
        AcpAgentDistribution binary = entry.distribution("binary");
        if (binary != null && binary.platforms().get(AcpAgentInstaller.currentPlatformKey()) != null) {
            return true;
        }
        return preferredPackageLauncher(entry) != null;
    }

    /**
     * @return whether the entry's files exist under the JIPipe install
     *         directory. This - not "a launch config resolves" - is the
     *         installed test: an npx package agent resolves a launch config
     *         whenever Node exists, without ever being installed here.
     */
    public boolean isInstalled(AcpAgentCatalogEntry entry) {
        if (entry == null) {
            return false;
        }
        Path agentRoot = userDir.resolve(AcpAgentInstaller.INSTALL_DIR).resolve(entry.id());
        if (!Files.isDirectory(agentRoot)) {
            return false;
        }
        try (var children = Files.list(agentRoot)) {
            return children.findAny().isPresent();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * @return the resolved package launcher (npx, then uvx) for the entry's
     *         package distribution, or null when the entry has no package
     *         distribution or its launcher is not on the PATH
     */
    private Path preferredPackageLauncher(AcpAgentCatalogEntry entry) {
        String kind = entry.distributionKind();
        if (!"npx".equals(kind) && !"uvx".equals(kind)) {
            return null;
        }
        String executable = "npx".equals(kind) ? "npx" : "uvx";
        return AcpAgentInstaller.cliAvailable(executable)
                ? Path.of(executable)
                : null;
    }

    /**
     * Deletes the installed files of one catalog agent (all versions) and
     * invalidates its cached launch config. Package-private filesystem work:
     * called on a background job by the store page's uninstall action (see
     * {@code AcpAgentInstallRunner.uninstallAsync}).
     *
     * @param registryId the agent's registry id (a bare id, no path separators)
     * @return true when something was deleted, false when nothing was installed
     */
    public boolean uninstallSync(String registryId) {
        if (registryId == null || registryId.isBlank()
                || registryId.contains("/") || registryId.contains("\\") || registryId.contains("..")) {
            return false;
        }
        Path agentRoot = userDir.resolve(AcpAgentInstaller.INSTALL_DIR).resolve(registryId).normalize();
        // Guard: the resolved path must stay inside the install root (a
        // symlinked entry must never escape it).
        Path installRoot = userDir.resolve(AcpAgentInstaller.INSTALL_DIR).normalize();
        if (!agentRoot.startsWith(installRoot) || agentRoot.equals(installRoot)
                || !Files.exists(agentRoot)) {
            return false;
        }
        boolean deleted = false;
        try (var walk = Files.walk(agentRoot)) {
            // Children before parents: the deepest paths first.
            for (Path path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                deleted |= Files.deleteIfExists(path);
            }
        } catch (java.io.IOException e) {
            logger.warn("Uninstalling agent '{}' failed: {}", registryId, e.toString(), e);
            return deleted;
        }
        invalidateConfig(AcpAgentInstaller.LAUNCH_CONFIG_ID_PREFIX + registryId);
        return deleted;
    }

    /**
     * Closes every open session and shuts down every agent connection.
     * Idempotent.
     * <p>
     * The order matters and is deliberate:
     * <ol>
     * <li>{@link AcpSessionManager#closeAll()} FIRST: each session close answers
     *     its pending permission asks via the connection manager's
     *     {@code cancelAsks} (task 13), which releases any bridge latch that is
     *     blocked waiting on the EDT presenter. This must run before the jobs are
     *     cancelled, or a blocked prompt would not be interrupted and a pending
     *     ask would never be answered.</li>
     * <li>{@link #aiExecutor}.cancelAll() SECOND: interrupts any AI job still
     *     queued. (A prompt already mid-flight in the SDK is not interruptible;
     *     its handle is closed by step 1, and the SDK's own close bound applies.)</li>
     * <li>{@link AcpConnectionManager#shutdownAll()} LAST: the SIGTERM path that
     *     terminates the agent processes. Running it last means the sessions are
     *     already torn down, so the connections are free to close.</li>
     * </ol>
     * This cannot deadlock: {@code closeAll()} does not need the executor, and
     * the bridge latch it releases is the very thing that would otherwise hold
     * a presentation thread.
     */
    public void shutdown() {
        try {
            sessions.closeAll();
        } catch (Throwable e) {
            logger.warn("Closing ACP sessions failed: {}", e.toString(), e);
        }
        try {
            aiExecutor.cancelAll();
        } catch (Throwable e) {
            logger.warn("Cancelling ACP jobs failed: {}", e.toString(), e);
        }
        try {
            connections.shutdownAll();
        } catch (Throwable e) {
            logger.warn("Shutting down ACP connections failed: {}", e.toString(), e);
        }
    }

    /**
     * Resolves the MCP server descriptors offered to agents on session open:
     * the JIPipe MCP broker (HTTP) when the MCP layer is enabled and the
     * broker is discoverable, otherwise nothing (fail-soft; see
     * {@link AcpMcpServerConfig#discoverSessionServers(Path)}).
     */
    private List<AcpSchema.McpServer> discoverMcpServers() {
        try {
            if (!MCPApplicationSettings.getInstance().isEnable()) {
                return List.of();
            }
        } catch (Throwable e) {
            // Headless or uninitialized settings: the discovery check below
            // still decides (no broker file, no tools offered).
        }
        return AcpMcpServerConfig.discoverSessionServers(userDir);
    }

    private AcpLaunchConfig resolveConfigFresh(String launchConfigId) {
        // The debug agent is built-in: resolved without the catalog cache, no
        // network, no external tooling (the same JVM spawn pattern as the MCP
        // broker).
        if (AcpDebugAgent.LAUNCH_CONFIG_ID.equals(launchConfigId)) {
            try {
                return AcpDebugAgent.launchConfigUnchecked(userDir);
            } catch (RuntimeException e) {
                logger.warn("Resolving the debug agent launch config failed: {}", e.toString(), e);
                return null;
            }
        }
        if (!launchConfigId.startsWith(AcpAgentInstaller.LAUNCH_CONFIG_ID_PREFIX)) {
            return null;
        }
        String registryId = launchConfigId.substring(AcpAgentInstaller.LAUNCH_CONFIG_ID_PREFIX.length());
        try {
            // Cache only: a hit is a file read, no network.
            Map<String, AcpAgentCatalogEntry> catalog = catalogById();
            AcpAgentCatalogEntry entry = catalog.get(registryId);
            if (entry == null) {
                if (catalog.isEmpty()) {
                    // The cache is missing or empty: the catalog has not been
                    // loaded yet. Fail with the actionable hint (open the AI
                    // settings store to fetch it) rather than a silent null.
                    logger.warn("Cannot resolve launch config '{}' because the ACP agent catalog "
                            + "is not cached yet - open the AI settings store to load it",
                            launchConfigId);
                } else {
                    logger.warn("Cannot resolve launch config '{}': agent '{}' is not in the "
                            + "cached ACP catalog", launchConfigId, registryId);
                }
                return null;
            }
            return AcpAgentInstaller.launchConfigFor(entry, installedCommand(entry));
        } catch (RuntimeException e) {
            logger.warn("Resolving launch config '{}' failed: {}", launchConfigId, e.toString(), e);
            return null;
        }
    }

    /**
     * @return the catalog entries by registry id, reading the cache file ONLY
     *         (no network; {@link AcpAgentCatalog#loadCached} never fetches and
     *         never throws). An empty result means the cache is missing or has
     *         no entries.
     */
    private Map<String, AcpAgentCatalogEntry> catalogById() {
        Path cacheFile = userDir.resolve("ai/acp-registry.json");
        java.util.List<AcpAgentCatalogEntry> entries = AcpAgentCatalog.loadCached(cacheFile);
        Map<String, AcpAgentCatalogEntry> byId = new LinkedHashMap<>();
        for (AcpAgentCatalogEntry entry : entries) {
            byId.put(entry.id(), entry);
        }
        return byId;
    }

    /**
     * @return the installed command of a binary catalog entry, or null when
     *         the entry is not a binary distribution or the install is not
     *         (yet) present. The install layout is the installer's
     *         {@code <userDir>/ai/acp-agents/<id>/<version>/extracted/<cmd>}
     *         (with the single top-level directory fallback, mirroring
     *         {@code AcpAgentInstaller.locateCommand}).
     */
    private Path installedCommand(AcpAgentCatalogEntry entry) {
        AcpAgentDistribution binary = entry.distribution("binary");
        if (binary == null) {
            return null;
        }
        AcpAgentBinary platformBinary = binary.platforms().get(AcpAgentInstaller.currentPlatformKey());
        if (platformBinary == null || platformBinary.cmd() == null) {
            return null;
        }
        String cmd = AcpAgentInstaller.stripDotSlash(platformBinary.cmd());
        Path extracted = userDir
                .resolve(AcpAgentInstaller.INSTALL_DIR)
                .resolve(entry.id())
                .resolve(entry.version())
                .resolve("extracted");
        // A missing directory is the NORMAL not-installed state (the picker
        // probes every catalog row on every render): return quietly, no log.
        if (!Files.isDirectory(extracted)) {
            return null;
        }
        try {
            Path direct = extracted.resolve(cmd);
            if (Files.isRegularFile(direct)) {
                return direct;
            }
            try (var children = Files.list(extracted)) {
                for (Path dir : children.filter(Files::isDirectory).toList()) {
                    Path nested = dir.resolve(cmd);
                    if (Files.isRegularFile(nested)) {
                        return nested;
                    }
                }
            }
        } catch (Exception e) {
            logger.debug("Locating the installed command of agent '{}' failed: {}",
                    entry.id(), e.toString(), e);
        }
        return null;
    }
}
