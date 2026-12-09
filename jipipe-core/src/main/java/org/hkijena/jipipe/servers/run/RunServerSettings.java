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

import java.nio.file.Path;

/**
 * Startup settings of a run server, parsed from command line flags by {@link RunServerProcess}.
 *
 * @param storageRoot    root for job directories, uploads, logs, and the token file
 * @param bindHost       interface to bind; defaults to loopback
 * @param port           0 means "let the OS pick"; the actual port is in the discovery file
 * @param workerLimit    how many runs may execute concurrently
 * @param token          the shared bearer token; null disables authentication (loopback only)
 * @param drainTimeout   how long shutdown waits for running jobs before canceling them
 * @param maxUploadBytes per-request upload limit
 * @param retention      how long terminal jobs and upload sessions are kept before the
 *                       retention sweep removes them
 * @param sweepInterval  how often the retention sweep runs
 * @param allowShutdown  whether {@code POST /api/v1/shutdown} is enabled (operator
 *                       convenience, off by default)
 */
public record RunServerSettings(Path storageRoot,
                                String bindHost,
                                int port,
                                int workerLimit,
                                String token,
                                java.time.Duration drainTimeout,
                                long maxUploadBytes,
                                java.time.Duration retention,
                                java.time.Duration sweepInterval,
                                boolean allowShutdown) {

    /**
     * Default per-request upload limit (2 GiB): large enough for project plus data bundles,
     * small enough that a runaway client cannot fill the disk unattended.
     */
    public static final long DEFAULT_MAX_UPLOAD_BYTES = 2L * 1024 * 1024 * 1024;

    /**
     * Default retention for terminal jobs and upload sessions (design 4.6/5.5).
     */
    public static final java.time.Duration DEFAULT_RETENTION = java.time.Duration.ofHours(24);

    /**
     * Default cadence of the retention sweep.
     */
    public static final java.time.Duration DEFAULT_SWEEP_INTERVAL = java.time.Duration.ofMinutes(15);

    public RunServerSettings {
        if (storageRoot == null) {
            throw new IllegalArgumentException("storageRoot is required");
        }
        if (bindHost == null || bindHost.isBlank()) {
            bindHost = "127.0.0.1";
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port must be within 0..65535");
        }
        if (workerLimit < 1) {
            throw new IllegalArgumentException("workerLimit must be >= 1");
        }
        if (drainTimeout == null) {
            drainTimeout = java.time.Duration.ZERO;
        }
        if (maxUploadBytes < 1) {
            throw new IllegalArgumentException("maxUploadBytes must be >= 1");
        }
        if (retention == null) {
            retention = DEFAULT_RETENTION;
        }
        if (sweepInterval == null || sweepInterval.isZero() || sweepInterval.isNegative()) {
            sweepInterval = DEFAULT_SWEEP_INTERVAL;
        }
    }

    /**
     * Convenience constructor with the defaults for the lifecycle settings.
     */
    public RunServerSettings(Path storageRoot, String bindHost, int port, int workerLimit,
                             String token, java.time.Duration drainTimeout, long maxUploadBytes) {
        this(storageRoot, bindHost, port, workerLimit, token, drainTimeout, maxUploadBytes,
                DEFAULT_RETENTION, DEFAULT_SWEEP_INTERVAL, false);
    }

    /**
     * Convenience constructor with the default upload limit.
     */
    public RunServerSettings(Path storageRoot, String bindHost, int port, int workerLimit,
                             String token, java.time.Duration drainTimeout) {
        this(storageRoot, bindHost, port, workerLimit, token, drainTimeout, DEFAULT_MAX_UPLOAD_BYTES);
    }

    /**
     * @return true when the server is reachable only from the local machine
     */
    public boolean isLoopbackOnly() {
        return bindHost.equals("127.0.0.1") || bindHost.equals("localhost") || bindHost.equals("::1");
    }
}