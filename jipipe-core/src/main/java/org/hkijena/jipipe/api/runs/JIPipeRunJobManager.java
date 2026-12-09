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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Owns run jobs for one server process (or, later, one in-process GUI session): submission,
 * queueing, concurrency, persistence, cancellation, and restart reclaim.
 * <p>
 * This class is the client-agnostic core of the run feature. It has no HTTP, no desktop, and
 * no knowledge of what its clients consider a "task"; the transport layer maps it onto a
 * protocol. See {@code docs/superpowers/specs/2026-12-08-headless-run-server-design.md}.
 * <p>
 * Threading: worker threads are created by this manager (one pool, {@code workerLimit}
 * threads). All job state is guarded by the per-manager lock; job snapshots handed out are
 * immutable, so clients never observe partial transitions.
 */
public final class JIPipeRunJobManager implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(JIPipeRunJobManager.class);

    private final Path storageRoot;
    private final JIPipeRunJobStore store;
    private final JIPipeRunUploadStore uploadStore;
    private final JIPipeRunJobExecutor executor;
    private final int workerLimit;
    private final Object lock = new Object();
    private final Map<String, JIPipeRunJob> jobs = new ConcurrentHashMap<>();
    private final Map<String, Future<?>> runningFutures = new ConcurrentHashMap<>();
    private final Map<String, String> idempotencyKeys = new ConcurrentHashMap<>();
    private final List<String> queue = new ArrayList<>();
    private final ExecutorService pool;
    private volatile boolean acceptingSubmissions = true;
    private volatile boolean closed = false;

    /**
     * @param storageRoot   root for job directories and the default file store
     * @param executor      executes accepted jobs
     * @param workerLimit   how many jobs may run concurrently (>= 1)
     */
    public JIPipeRunJobManager(Path storageRoot, JIPipeRunJobExecutor executor, int workerLimit) {
        this(storageRoot, new FileJIPipeRunJobStore(storageRoot), executor, workerLimit);
    }

    public JIPipeRunJobManager(Path storageRoot, JIPipeRunJobStore store, JIPipeRunJobExecutor executor, int workerLimit) {
        this(storageRoot, store, new FileJIPipeRunUploadStore(storageRoot), executor, workerLimit);
    }

    public JIPipeRunJobManager(Path storageRoot, JIPipeRunJobStore store, JIPipeRunUploadStore uploadStore,
                               JIPipeRunJobExecutor executor, int workerLimit) {
        if (workerLimit < 1) {
            throw new IllegalArgumentException("workerLimit must be >= 1");
        }
        this.storageRoot = storageRoot;
        this.store = store;
        this.uploadStore = uploadStore;
        this.executor = executor;
        this.workerLimit = workerLimit;
        AtomicInteger counter = new AtomicInteger();
        this.pool = Executors.newFixedThreadPool(workerLimit, runnable -> {
            Thread thread = new Thread(runnable, "jipipe-run-worker-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * Restores persisted jobs, applies the restart reclaim rule, and re-enqueues queued jobs.
     * <p>
     * Reclaim rule (design 4.6): a job that was {@link JIPipeRunJobState#RUNNING} when the
     * previous process stopped cannot be resumed, so it becomes {@link JIPipeRunJobState#FAILED};
     * a job that was {@link JIPipeRunJobState#QUEUED} never started and is re-enqueued.
     *
     * @return the number of jobs restored
     */
    public int initialize() throws IOException {
        List<JIPipeRunJob> restored = new ArrayList<>();
        for (JIPipeRunJob job : store.loadAll()) {
            JIPipeRunJob current = job;
            if (current.getState() == JIPipeRunJobState.RUNNING) {
                current = current.withState(JIPipeRunJobState.FAILED, Instant.now())
                        .withResult(new JIPipeRunResult(null, List.of(), "interrupted by server shutdown"),
                                "interrupted by server shutdown");
                store.save(current);
            }
            jobs.put(current.getId(), current);
            if (current.getState() == JIPipeRunJobState.QUEUED) {
                restored.add(current);
            }
        }
        restored.sort(Comparator.comparing(JIPipeRunJob::getCreatedAt));
        synchronized (lock) {
            for (JIPipeRunJob job : restored) {
                queue.add(job.getId());
            }
            dispatch();
        }
        LOGGER.info("Run job manager initialized: {} job(s) restored, {} queued", jobs.size(), restored.size());
        return restored.size();
    }

    public Path getStorageRoot() {
        return storageRoot;
    }

    public Path getJobDirectory(String jobId) {
        return storageRoot.resolve("jobs").resolve(jobId);
    }

    public int getWorkerLimit() {
        return workerLimit;
    }

    public int getQueuedCount() {
        synchronized (lock) {
            return queue.size();
        }
    }

    public int getRunningCount() {
        synchronized (lock) {
            return (int) jobs.values().stream().filter(j -> j.getState() == JIPipeRunJobState.RUNNING).count();
        }
    }

    public boolean isAcceptingSubmissions() {
        return acceptingSubmissions && !closed;
    }

    /**
     * Submits a job. The project is copied into the job directory before the method returns,
     * so later changes to the client's file cannot affect the accepted job.
     *
     * @param request        the request
     * @param idempotencyKey optional key; a repeat submit with the same key returns the
     *                       original job instead of creating a second one
     * @return the job snapshot, or the already-known job for a repeated idempotency key
     * @throws IOException if the job directory or project copy cannot be created
     */
    public JIPipeRunJob submit(JIPipeRunRequest request, String idempotencyKey) throws IOException {
        if (!isAcceptingSubmissions()) {
            throw new JIPipeRunManagerClosedException("The run server is not accepting new jobs");
        }
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            String existingId = idempotencyKeys.get(idempotencyKey);
            if (existingId != null) {
                JIPipeRunJob existing = jobs.get(existingId);
                if (existing != null) {
                    return existing;
                }
            }
        }

        JIPipeRunJob job = JIPipeRunJob.create(request);
        Path jobDir = getJobDirectory(job.getId());
        Files.createDirectories(jobDir);
        // The project copy's directory is the run's data root: relative paths inside the
        // pipeline resolve against it, so input artifacts are materialized next to the
        // project file under their relative names.
        Path projectDir = jobDir.resolve("project");
        Files.createDirectories(projectDir);
        materializeProject(request.getProject(), projectDir.resolve("project.jip"));
        for (JIPipeRunInputArtifact input : request.getInputs()) {
            materializeInput(input, projectDir);
        }
        Files.createDirectories(jobDir.resolve("output"));
        Files.createDirectories(jobDir.resolve("logs"));

        synchronized (lock) {
            jobs.put(job.getId(), job);
            if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                idempotencyKeys.put(idempotencyKey, job.getId());
            }
            persistenceSave(job);
            queue.add(job.getId());
            dispatch();
        }
        LOGGER.info("Submitted run job {}", job.getId());
        return job;
    }

    /**
     * Cancels a job.
     * <ul>
     *     <li>queued: removed from the queue and canceled immediately</li>
     *     <li>running: a cancellation request is recorded and the worker is interrupted; the
     *     job becomes canceled when the worker stops</li>
     * </ul>
     *
     * @return the snapshot at the moment of the call
     * @throws JIPipeRunJobConflictException if the job is already terminal (and not canceled)
     */
    public JIPipeRunJob cancel(String jobId) {
        synchronized (lock) {
            JIPipeRunJob job = requireJob(jobId);
            if (job.getState() == JIPipeRunJobState.CANCELED) {
                return job;
            }
            if (job.getState().isTerminal()) {
                throw new JIPipeRunJobConflictException("Job '" + jobId + "' is already " + job.getState());
            }
            if (job.getState() == JIPipeRunJobState.QUEUED) {
                queue.remove(jobId);
                JIPipeRunJob canceled = job.withState(JIPipeRunJobState.CANCELED, Instant.now())
                        .withResult(new JIPipeRunResult(null, List.of(), "canceled before start"), "canceled before start");
                jobs.put(jobId, canceled);
                persistenceSave(canceled);
                LOGGER.info("Canceled queued run job {}", jobId);
                return canceled;
            }
            // Running: flip the flag, signal the run's cooperative cancellation (progress
            // info; also terminates child process trees), interrupt the worker, and let the
            // worker settle the state.
            JIPipeRunJob requested = job.withCancelRequested(true);
            jobs.put(jobId, requested);
            persistenceSave(requested);
            signalExecutorCancel(requested);
            Future<?> future = runningFutures.get(jobId);
            if (future != null) {
                future.cancel(true);
            }
            // The worker task may never have started (dispatch marks the job RUNNING before
            // the pool thread picks the task up): settle it here so it cannot leak. The
            // worker's own settle is a no-op for terminal states.
            settleIfStillRunning(jobId, "canceled");
            LOGGER.info("Requested cancellation of running run job {}", jobId);
            return requested;
        }
    }

    /**
     * Signals the executor's cancel hook for a running job (best effort; the interrupt is
     * the backstop).
     */
    private void signalExecutorCancel(JIPipeRunJob job) {
        try {
            executor.cancel(job);
        } catch (Exception e) {
            LOGGER.warn("Run job {}: executor cancel hook failed", job.getId(), e);
        }
    }

    /**
     * Deletes a terminal job and its directory.
     *
     * @throws JIPipeRunJobConflictException if the job is not terminal
     */
    public void delete(String jobId) throws IOException {
        synchronized (lock) {
            JIPipeRunJob job = jobs.get(jobId);
            if (job == null) {
                throw new JIPipeRunJobNotFoundException("Unknown job '" + jobId + "'");
            }
            if (!job.getState().isTerminal()) {
                throw new JIPipeRunJobConflictException("Job '" + jobId + "' is " + job.getState() + ", not terminal");
            }
            jobs.remove(jobId);
            store.delete(jobId);
        }
        LOGGER.info("Deleted run job {}", jobId);
    }

    public Optional<JIPipeRunJob> find(String jobId) {
        return Optional.ofNullable(jobs.get(jobId));
    }

    public JIPipeRunJob get(String jobId) {
        synchronized (lock) {
            return requireJob(jobId);
        }
    }

    /**
     * @return all jobs, newest first
     */
    public List<JIPipeRunJob> list() {
        List<JIPipeRunJob> result = new ArrayList<>(jobs.values());
        result.sort(Comparator.comparing(JIPipeRunJob::getCreatedAt).reversed());
        return result;
    }

    /**
     * Stops accepting submissions, cancels queued jobs, interrupts running jobs, waits for the
     * workers to settle their states, and shuts the pool down (drain timeout 0: running jobs
     * are canceled immediately).
     */
    @Override
    public void close() {
        close(java.time.Duration.ZERO);
    }

    /**
     * Draining shutdown (design 10.3): stops accepting submissions, cancels queued jobs
     * ("canceled by server shutdown"), and then either waits up to {@code drainTimeout} for
     * the running jobs to finish on their own or - with a timeout of zero - cancels them
     * immediately. After the timeout the remaining running jobs are canceled. Waits for the
     * workers to settle their states and shuts the pool down. Calling this more than once is
     * a no-op.
     *
     * @param drainTimeout how long to wait for running jobs before canceling them
     */
    public void close(java.time.Duration drainTimeout) {
        if (drainTimeout == null) {
            drainTimeout = java.time.Duration.ZERO;
        }
        closed = true;
        acceptingSubmissions = false;
        List<Future<?>> running;
        synchronized (lock) {
            List<String> queued = new ArrayList<>(queue);
            queue.clear();
            for (String jobId : queued) {
                JIPipeRunJob job = jobs.get(jobId);
                if (job != null && job.getState() == JIPipeRunJobState.QUEUED) {
                    JIPipeRunJob canceled = job.withState(JIPipeRunJobState.CANCELED, Instant.now())
                            .withResult(new JIPipeRunResult(null, List.of(), "canceled by server shutdown"),
                                    "canceled by server shutdown");
                    jobs.put(jobId, canceled);
                    persistenceSave(canceled);
                }
            }
            running = new ArrayList<>(runningFutures.values());
        }
        if (drainTimeout.isZero() || drainTimeout.isNegative()) {
            cancelRunning(running);
        } else {
            // Drain: let the running jobs finish; cancel whatever is still running after the
            // timeout.
            long deadline = System.nanoTime() + drainTimeout.toNanos();
            for (Future<?> future : running) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    break;
                }
                try {
                    future.get(remaining, java.util.concurrent.TimeUnit.NANOSECONDS);
                } catch (java.util.concurrent.TimeoutException e) {
                    break;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (java.util.concurrent.ExecutionException e) {
                    // The worker settles the job state itself.
                }
            }
            cancelRunning(running);
        }
        pool.shutdown();
        try {
            if (!pool.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS)) {
                pool.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            pool.shutdownNow();
        }
        LOGGER.info("Run job manager closed");
    }

    /**
     * Signals the executor's cancel hook and interrupts the workers of the given futures.
     * Jobs whose worker task never ran (or did not settle before the interrupt) are settled
     * here so a cancel or shutdown cannot leave a job stuck in RUNNING.
     */
    private void cancelRunning(List<Future<?>> futures) {
        synchronized (lock) {
            for (Map.Entry<String, Future<?>> entry : runningFutures.entrySet()) {
                JIPipeRunJob job = jobs.get(entry.getKey());
                if (job != null && job.getState() == JIPipeRunJobState.RUNNING) {
                    signalExecutorCancel(job);
                }
            }
        }
        for (Future<?> future : futures) {
            future.cancel(true);
        }
        synchronized (lock) {
            for (String jobId : new ArrayList<>(runningFutures.keySet())) {
                settleIfStillRunning(jobId, "canceled by server shutdown");
            }
        }
    }

    // ===== retention =====

    /**
     * Removes jobs whose terminal state is older than {@code maxAge} (record and directory)
     * and upload sessions created more than {@code maxAge} ago (any state; an open session
     * that old is abandoned). Non-terminal jobs are never swept. Called on server start and
     * periodically by the transport (design 4.6).
     *
     * @param maxAge maximum age (of the terminal state, resp. of the session's creation)
     * @return the number of removed jobs and sessions
     */
    public int sweepExpired(java.time.Duration maxAge) {
        java.time.Instant now = java.time.Instant.now();
        int swept = 0;
        synchronized (lock) {
            for (JIPipeRunJob job : new ArrayList<>(jobs.values())) {
                if (!job.getState().isTerminal() || job.getFinishedAt() == null) {
                    continue;
                }
                if (job.getFinishedAt().plus(maxAge).isAfter(now)) {
                    continue;
                }
                jobs.remove(job.getId());
                idempotencyKeys.values().removeIf(jobId -> jobId.equals(job.getId()));
                try {
                    store.delete(job.getId());
                    swept++;
                    LOGGER.info("Swept expired run job {}", job.getId());
                } catch (IOException e) {
                    LOGGER.error("Could not sweep run job {}", job.getId(), e);
                    jobs.put(job.getId(), job);
                }
            }
        }
        try {
            for (JIPipeRunUploadSession session : uploadStore.list()) {
                if (session.getCreatedAt().plus(maxAge).isAfter(now)) {
                    continue;
                }
                uploadStore.delete(session.getId());
                swept++;
                LOGGER.info("Swept expired upload session {}", session.getId());
            }
        } catch (IOException e) {
            LOGGER.error("Could not sweep upload sessions", e);
        }
        return swept;
    }

    // ===== internal =====

    private void dispatch() {
        while (!closed && queue.size() > 0) {
            if (runningFutures.size() >= workerLimit) {
                return;
            }
            String jobId = queue.remove(0);
            JIPipeRunJob job = jobs.get(jobId);
            if (job == null || job.getState() != JIPipeRunJobState.QUEUED) {
                continue;
            }
            JIPipeRunJob running = job.withState(JIPipeRunJobState.RUNNING, Instant.now());
            jobs.put(jobId, running);
            persistenceSave(running);
            runningFutures.put(jobId, pool.submit(() -> runJob(jobId)));
        }
    }

    private void runJob(String jobId) {
        try {
            JIPipeRunJob job = jobs.get(jobId);
            if (job == null) {
                return;
            }
            Path jobDir = getJobDirectory(jobId);
            JIPipeRunJobOutcome outcome;
            try {
                outcome = executor.execute(job, jobDir);
            } catch (InterruptedException | CancellationException e) {
                // The job was canceled: settle the state.
                settleCanceled(jobId);
                return;
            } catch (Throwable t) {
                // Includes OutOfMemoryError: the job fails, the worker survives.
                LOGGER.error("Run job {} failed", jobId, t);
                settleFailed(jobId, t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                return;
            }
            if (outcome.succeeded()) {
                settleSucceeded(jobId, outcome.runUuid());
            } else {
                settleFailed(jobId, outcome.failure());
            }
        } finally {
            synchronized (lock) {
                runningFutures.remove(jobId);
                dispatch();
            }
        }
    }

    private void settleSucceeded(String jobId, String runUuid) {
        synchronized (lock) {
            JIPipeRunJob job = jobs.get(jobId);
            if (job == null || job.getState().isTerminal()) {
                // Already settled (e.g. by a cancel that hit a dropped worker task).
                return;
            }
            if (job.isCancelRequested()) {
                settleCanceledLocked(jobId, job, runUuid);
                return;
            }
            List<JIPipeRunOutputArtifact> artifacts;
            try {
                artifacts = executor.listArtifacts(job, getJobDirectory(jobId));
            } catch (IOException e) {
                artifacts = List.of();
            }
            JIPipeRunJob finished = job.withState(JIPipeRunJobState.SUCCEEDED, Instant.now())
                    .withResult(new JIPipeRunResult(runUuid, artifacts, null), null);
            jobs.put(jobId, finished);
            persistenceSave(finished);
            LOGGER.info("Run job {} succeeded", jobId);
        }
    }

    private void settleFailed(String jobId, String failure) {
        synchronized (lock) {
            JIPipeRunJob job = jobs.get(jobId);
            if (job == null || job.getState().isTerminal()) {
                return;
            }
            if (job.isCancelRequested()) {
                settleCanceledLocked(jobId, job, null);
                return;
            }
            JIPipeRunJob finished = job.withState(JIPipeRunJobState.FAILED, Instant.now())
                    .withResult(new JIPipeRunResult(null, List.of(), failure), failure);
            jobs.put(jobId, finished);
            persistenceSave(finished);
            LOGGER.warn("Run job {} failed: {}", jobId, failure);
        }
    }

    private void settleCanceled(String jobId) {
        synchronized (lock) {
            JIPipeRunJob job = jobs.get(jobId);
            if (job == null) {
                return;
            }
            settleCanceledLocked(jobId, job, null);
        }
    }

    private void settleCanceledLocked(String jobId, JIPipeRunJob job, String runUuid) {
        if (job.getState().isTerminal()) {
            return;
        }
        JIPipeRunJob finished = job.withState(JIPipeRunJobState.CANCELED, Instant.now())
                .withResult(new JIPipeRunResult(runUuid, List.of(), "canceled"), "canceled");
        jobs.put(jobId, finished);
        persistenceSave(finished);
        LOGGER.info("Run job {} canceled", jobId);
    }

    /**
     * Settles a RUNNING job to CANCELED unless a worker already did (or is about to do) it:
     * a cancel or shutdown that drops a worker task before it runs must still settle the job.
     */
    private void settleIfStillRunning(String jobId, String message) {
        synchronized (lock) {
            JIPipeRunJob job = jobs.get(jobId);
            if (job == null || job.getState() != JIPipeRunJobState.RUNNING) {
                return;
            }
            JIPipeRunJob finished = job.withState(JIPipeRunJobState.CANCELED, Instant.now())
                    .withResult(new JIPipeRunResult(null, List.of(), message), message);
            jobs.put(jobId, finished);
            persistenceSave(finished);
            LOGGER.info("Run job {} canceled without a worker ({}); ", jobId, message);
        }
    }

    private JIPipeRunJob requireJob(String jobId) {
        JIPipeRunJob job = jobs.get(jobId);
        if (job == null) {
            throw new JIPipeRunJobNotFoundException("Unknown job '" + jobId + "'");
        }
        return job;
    }

    private void persistenceSave(JIPipeRunJob job) {
        try {
            store.save(job);
        } catch (IOException e) {
            LOGGER.error("Failed to persist run job {} in state {}", job.getId(), job.getState(), e);
        }
    }

    private void materializeInput(JIPipeRunInputArtifact input, Path projectDir) throws IOException {
        Path destination = projectDir.resolve(input.getName());
        Files.createDirectories(destination.getParent());
        if (input.getSourcePath() != null) {
            Path source = Path.of(input.getSourcePath());
            if (!Files.isRegularFile(source)) {
                throw new IOException("Input artifact '" + input.getName() + "' does not exist: " + source);
            }
            Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING);
        } else {
            requireCompletedUpload(input.getSourceUploadId());
            Path uploaded = storageRoot.resolve("uploads").resolve(input.getSourceUploadId())
                    .resolve(input.getName());
            if (!Files.isRegularFile(uploaded)) {
                throw new IOException("Input artifact '" + input.getName()
                        + "' was not uploaded to session '" + input.getSourceUploadId() + "'");
            }
            Files.copy(uploaded, destination, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void materializeProject(JIPipeRunProjectSource source, Path destination) throws IOException {
        if (source.getKind() == JIPipeRunProjectSourceKind.PATH) {
            Path path = source.getPath();
            if (!Files.isRegularFile(path)) {
                throw new IOException("Project file does not exist: " + path);
            }
            Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING);
        } else {
            requireCompletedUpload(source.getUploadId());
            JIPipeRunUploadSession session = uploadStore.find(source.getUploadId()).orElseThrow();
            Path uploaded = storageRoot.resolve("uploads").resolve(source.getUploadId());
            // The project is the lexicographically smallest .jip in the session. The rest of
            // the session is materialized next to the project copy so relative pipeline paths
            // resolve (4.5) - this is what makes zip bundles work without rewriting.
            String projectName = session.getFiles().stream()
                    .map(JIPipeRunUploadSession.StoredFile::name)
                    .filter(name -> name.endsWith(".jip"))
                    .sorted().findFirst()
                    .orElseThrow(() -> new IOException("Upload session '" + source.getUploadId()
                            + "' contains no .jip project"));
            Files.copy(uploaded.resolve(projectName), destination, StandardCopyOption.REPLACE_EXISTING);
            Path projectDir = destination.getParent();
            for (JIPipeRunUploadSession.StoredFile file : session.getFiles()) {
                if (file.name().equals(projectName)) {
                    continue;
                }
                Path target = projectDir.resolve(file.name());
                Files.createDirectories(target.getParent());
                Files.copy(uploaded.resolve(file.name()), target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /**
     * A session referenced from a run request must exist and be completed; the transport
     * pre-validates this (HTTP 400) and this is the backstop for races.
     */
    private void requireCompletedUpload(String uploadId) throws IOException {
        JIPipeRunUploadSession session = uploadStore.find(uploadId).orElseThrow(() ->
                new IOException("Unknown upload session '" + uploadId + "'"));
        if (session.getState() != JIPipeRunUploadSession.State.COMPLETED) {
            throw new IOException("Upload session '" + uploadId + "' is "
                    + session.getState() + ", not completed");
        }
    }

    /**
     * @return the store backing upload sessions (the transport uses the same instance)
     */
    public JIPipeRunUploadStore getUploadStore() {
        return uploadStore;
    }
}