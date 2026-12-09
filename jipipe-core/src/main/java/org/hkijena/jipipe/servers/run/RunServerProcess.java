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

package org.hkijena.jipipe.servers.run;

import net.imagej.ImageJ;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.servers.SharedServerProcess;
import org.hkijena.jipipe.api.servers.SharedServerDiscoveryFile;
import org.hkijena.jipipe.api.service.JIPipeService;
import org.hkijena.jipipe.api.service.JIPipeServiceInitializationSettings;
import org.hkijena.jipipe.api.service.JIPipeServiceMode;
import org.hkijena.jipipe.plugins.settings.application.JIPipeExtensionApplicationSettings;
import org.hkijena.jipipe.api.runs.JIPipeGraphRunJobExecutor;
import org.hkijena.jipipe.api.runs.JIPipeRunJobManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;

/**
 * The run server process: parses flags, initializes the headless JIPipe service (identical to
 * the launcher's headless {@code run} command), starts the job manager and the HTTP server,
 * writes the discovery file, and blocks until SIGTERM.
 * <p>
 * Startup contract for clients (design 9): start with {@code --storage-dir} and an optional
 * {@code --port}, poll {@code GET /health} until 200, then {@code GET /api/v1/server} until
 * {@code ready}; the token is in {@code <storage-dir>/token} (generated on first start).
 * A startup failure exits non-zero with the reason on stderr.
 */
public final class RunServerProcess {

    private static final Logger LOGGER = LoggerFactory.getLogger(RunServerProcess.class);

    private RunServerProcess() {
    }

    /**
     * JVM entrypoint; exits with {@link #runServer(String...)}'s result.
     */
    public static void main(String[] args) {
        System.exit(runServer(args));
    }

    /**
     * Programmatic entrypoint. The launcher's {@code server run}
     * subcommand forwards here.
     *
     * @param args flags: --storage-dir <path>, --port <n> (0 = auto), --host <addr>,
     *             --workers <n>, --token <secret> (default: generated file), --no-token
     * @return process exit code (0 on clean SIGTERM shutdown)
     */
    public static int runServer(String... args) {
        RunServerSettings settings;
        try {
            settings = parseArgs(args);
        } catch (IllegalArgumentException e) {
            System.err.println("Invalid arguments: " + e.getMessage());
            return 2;
        }
        try {
            return run(settings);
        } catch (Throwable t) {
            System.err.println("Run server failed: " + t);
            t.printStackTrace();
            return 1;
        }
    }

    private static RunServerSettings parseArgs(String[] args) {
        Path storageRoot = null;
        int port = 0;
        String host = "127.0.0.1";
        int workers = 1;
        String token = null;
        boolean noToken = false;
        long maxUploadMb = RunServerSettings.DEFAULT_MAX_UPLOAD_BYTES / (1024 * 1024);
        long drainSeconds = 0;
        long retentionHours = RunServerSettings.DEFAULT_RETENTION.toHours();
        boolean allowShutdown = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--storage-dir" -> storageRoot = Paths.get(args[++i]);
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--host" -> host = args[++i];
                case "--workers" -> workers = Integer.parseInt(args[++i]);
                case "--token" -> token = args[++i];
                case "--no-token" -> noToken = true;
                case "--max-upload-mb" -> maxUploadMb = Long.parseLong(args[++i]);
                case "--drain-seconds" -> drainSeconds = Long.parseLong(args[++i]);
                case "--retention-hours" -> retentionHours = Long.parseLong(args[++i]);
                case "--allow-shutdown" -> allowShutdown = true;
                default -> throw new IllegalArgumentException("Unknown argument: " + args[i]);
            }
        }
        if (storageRoot == null) {
            throw new IllegalArgumentException("--storage-dir is required");
        }
        if (!noToken && token == null) {
            token = readOrCreateToken(storageRoot);
        }
        return new RunServerSettings(storageRoot, host, port, workers, token,
                Duration.ofSeconds(drainSeconds), maxUploadMb * 1024 * 1024,
                Duration.ofHours(retentionHours), RunServerSettings.DEFAULT_SWEEP_INTERVAL,
                allowShutdown);
    }

    /**
     * Reads the token file or creates one with owner-only permissions (the MCP token-file
     * precedent). The generated token is 32 random bytes, hex-encoded.
     */
    private static String readOrCreateToken(Path storageRoot) {
        Path tokenFile = storageRoot.resolve("token");
        try {
            if (Files.isRegularFile(tokenFile)) {
                String token = Files.readString(tokenFile).trim();
                if (!token.isEmpty()) {
                    return token;
                }
            }
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            String token = HexFormat.of().formatHex(bytes);
            Files.createDirectories(storageRoot);
            Files.writeString(tokenFile, token + "\n");
            try {
                Files.setPosixFilePermissions(tokenFile,
                        java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException ignored) {
                // Windows: rely on the default ACLs.
            }
            return token;
        } catch (java.io.IOException e) {
            throw new RuntimeException("Could not read or create the token file " + tokenFile + ": " + e.getMessage(), e);
        }
    }

    private static int run(RunServerSettings settings) throws Exception {
        // 1. Headless JIPipe service init: identical to the launcher's headless run command.
        JIPipeServiceInitializationSettings initializationSettings = new JIPipeServiceInitializationSettings();
        initializationSettings.setMode(JIPipeServiceMode.Headless);
        ImageJ ij = new ImageJ();
        JIPipeService service = JIPipe.createInstance(ij.context(), initializationSettings);
        JIPipeExtensionApplicationSettings extensionSettings = JIPipeExtensionApplicationSettings.getInstanceFromRaw();
        extensionSettings.setSilent(true);
        service.ensureInitialized();
        JIPipe.abortIfInitializationFailed(service);

        // 2. Job manager + reclaim.
        JIPipeRunJobManager jobManager = new JIPipeRunJobManager(settings.storageRoot(),
                new JIPipeGraphRunJobExecutor(), settings.workerLimit());
        int restored = jobManager.initialize();

        // 3. HTTP transport.
        RunServer server = new RunServer(settings, jobManager);
        server.start();
        server.markReady();

        // 4. Discovery file + shutdown hooks (parent monitoring is intentionally off:
        // a run server outlives its client connection; it exits on SIGTERM only).
        Path discoveryFile = settings.storageRoot().resolve("run-server").resolve("discovery.json");
        SharedServerDiscoveryFile.write(discoveryFile, ProcessHandle.current().pid(), server.getPort(),
                java.time.Instant.now().toString());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            LOGGER.info("Run server shutting down");
            SharedServerDiscoveryFile.delete(discoveryFile);
            // stop() drains or cancels the jobs per the configured drain timeout, then closes
            // the job manager before the listener goes down.
            server.stop();
        }, "Run-Server-Shutdown-Hook"));

        LOGGER.info("Run server ready on {}:{} ({} job(s) restored)", settings.bindHost(), server.getPort(), restored);

        Thread.currentThread().join();
        return 0;
    }
}