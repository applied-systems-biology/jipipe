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

package org.hkijena.jipipe.api.runs;

import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.run.JIPipeGraphRun;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * The production {@link JIPipeRunJobExecutor}: loads the job's project copy, applies the
 * request through {@link JIPipeRunProjectApplier}, and executes it with
 * {@link JIPipeGraphRun} exactly as the launcher's headless {@code run} command does.
 * <p>
 * Cancellation: the manager calls {@link #cancel}, which cancels the run's progress info.
 * The graph run observes the cancellation between algorithm batches and stops; child
 * processes spawned by algorithms (R, python, ImageJ macros) are terminated through the
 * existing process supervision ({@code RunCancellationWatchdog} kills the process tree when
 * the progress info is canceled). The worker thread is interrupted as a backstop, and the
 * executor rethrows {@link InterruptedException} so the manager settles the job as canceled.
 */
public final class JIPipeGraphRunJobExecutor implements JIPipeRunJobExecutor {

    private static final Logger LOGGER = LoggerFactory.getLogger(JIPipeGraphRunJobExecutor.class);

    private static final Set<String> IMAGE_EXTENSIONS = Set.of("png", "tif", "tiff", "jpg", "jpeg", "bmp", "gif", "ome.tif");
    private static final Set<String> TABLE_EXTENSIONS = Set.of("csv", "tsv", "xlsx", "ods", "parquet");
    private static final Set<String> TEXT_EXTENSIONS = Set.of("txt", "log", "json", "xml", "html", "md", "yaml", "yml");

    /**
     * The progress info of the run currently executing per job, reachable by the cancel hook.
     */
    private final Map<String, JIPipeProgressInfo> activeRuns = new ConcurrentHashMap<>();

    @Override
    public JIPipeRunJobOutcome execute(JIPipeRunJob job, Path jobDir) throws InterruptedException {
        // The project copy and the input artifacts share the project directory: relative paths
        // inside the pipeline resolve against it.
        Path projectFile = jobDir.resolve("project").resolve("project.jip");
        Path outputDir = jobDir.resolve("output");
        JIPipeProgressInfo progress = new JIPipeProgressInfo();
        progress.setLogToStdOut(false);

        JIPipeRunProjectApplier.AppliedRun applied;
        try {
            applied = JIPipeRunProjectApplier.loadAndApply(projectFile, job.getRequest(), progress);
        } catch (IOException e) {
            return JIPipeRunJobOutcome.failed(null, "Could not load project: " + e.getMessage());
        } catch (JIPipeRunRequestException e) {
            return JIPipeRunJobOutcome.failed(null, e.getMessage());
        }

        // Contain the run's temporary data (including the progress store) inside the job
        // directory: force per-project temp directories and override the project's temp
        // location. Without this, the run writes into JIPipe's global temp base, which the
        // job cannot clean up and the progress endpoint cannot find.
        org.hkijena.jipipe.plugins.settings.application.JIPipeRuntimeApplicationSettings.getInstance()
                .setPerProjectTempDirectory(true);
        org.hkijena.jipipe.plugins.settings.project.JIPipeDataStorageProjectSettings storageSettings =
                applied.project().getSettingsSheet(
                        org.hkijena.jipipe.plugins.settings.project.JIPipeDataStorageProjectSettings.class);
        storageSettings.setForceGlobalTempDirectory(false);
        storageSettings.setOverrideTempDirectory(
                new org.hkijena.jipipe.plugins.parameters.library.primitives.optional.OptionalPathParameter(
                        jobDir, true));

        String runUuid = null;
        try {
            // Construct first: the run's own UUID names both the output folder and the
            // progress store file.
            JIPipeGraphRun run = new JIPipeGraphRun(applied.project(), applied.configuration());
            runUuid = run.getRunUUID().toString();
            applied.configuration().setOutputPath(outputDir.resolve(runUuid));
            activeRuns.put(job.getId(), run.getProgressInfo());

            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("Job canceled before execution");
            }
            run.run();
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("Job interrupted");
            }
            return JIPipeRunJobOutcome.success(runUuid);
        } catch (InterruptedException e) {
            throw e;
        } catch (Throwable t) {
            LOGGER.warn("Run job {} failed", job.getId(), t);
            return JIPipeRunJobOutcome.failed(null, t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
        } finally {
            activeRuns.remove(job.getId());
            // The run wrote its progress store into the project's temporary base
            // (<jobDir>/JIPipe.tmp.dir/<random>/logs/<runUuid>.ndjson); move it into the job's
            // own logs directory so the finished job stays self-contained. Must happen before
            // project.close(), which may clean the temporary directory. The project caches its
            // temporary base, so asking again returns the directory run() actually used.
            if (runUuid != null) {
                moveProgressStore(applied.project().getTemporaryBaseDirectory(), jobDir, runUuid);
            }
            try {
                applied.project().close(progress.resolve("Cleanup"));
            } catch (Exception e) {
                LOGGER.warn("Failed to close project of run job {}", job.getId(), e);
            }
        }
    }

    @Override
    public void cancel(JIPipeRunJob job) {
        JIPipeProgressInfo progressInfo = activeRuns.get(job.getId());
        if (progressInfo != null) {
            LOGGER.info("Canceling the pipeline run of job {}", job.getId());
            progressInfo.cancel("canceled by the run server");
        }
    }

    /**
     * Moves the run's NDJSON progress store from the project's temporary base into
     * {@code <jobDir>/logs/}. Best effort: a missing store (run never started) is not an error.
     */
    private static void moveProgressStore(Path projectTempBase, Path jobDir, String runUuid) {
        try {
            Path source = projectTempBase.resolve("logs").resolve(runUuid + ".ndjson");
            Path target = jobDir.resolve("logs").resolve(runUuid + ".ndjson");
            if (Files.isRegularFile(source)) {
                Files.createDirectories(target.getParent());
                try {
                    Files.move(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                    Files.move(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } else {
                LOGGER.warn("Progress store {} was not found under {}", runUuid, source);
            }
        } catch (Exception e) {
            LOGGER.warn("Could not move the progress store of run {}", runUuid, e);
        }
    }

    @Override
    public List<JIPipeRunOutputArtifact> listArtifacts(JIPipeRunJob job, Path jobDir) throws IOException {
        List<JIPipeRunOutputArtifact> artifacts = new ArrayList<>();
        Path outputDir = jobDir.resolve("output");
        if (!Files.isDirectory(outputDir)) {
            return artifacts;
        }
        try (Stream<Path> stream = Files.walk(outputDir)) {
            List<Path> files = stream.filter(Files::isRegularFile).sorted().toList();
            for (Path file : files) {
                String name = outputDir.relativize(file).toString().replace('\\', '/');
                artifacts.add(new JIPipeRunOutputArtifact(artifactId(name), name, classify(name),
                        Files.size(file), sha256(file)));
            }
        }
        return artifacts;
    }

    /**
     * An artifact id derived from the relative name, so it is stable across restarts without
     * an extra index. URL-safe base64 of the name keeps ids filename-friendly.
     */
    private static String artifactId(String name) {
        return java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static String classify(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        String extension = dot >= 0 ? lower.substring(dot + 1) : "";
        if (lower.endsWith(".ome.tif") || IMAGE_EXTENSIONS.contains(extension)) {
            return "image";
        }
        if (TABLE_EXTENSIONS.contains(extension)) {
            return "table";
        }
        if (TEXT_EXTENSIONS.contains(extension)) {
            return "text";
        }
        return "other";
    }

    private static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file);
                 DigestInputStream digestStream = new DigestInputStream(in, digest)) {
                byte[] buffer = new byte[8192];
                while (digestStream.read(buffer) >= 0) {
                    // consume
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 is not available", e);
        }
    }
}