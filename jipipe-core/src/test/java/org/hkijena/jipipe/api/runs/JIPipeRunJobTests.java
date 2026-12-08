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

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Contract tests for the run job model: state machine, store round-trip, manager lifecycle,
 * cancellation, idempotency, and restart reclaim. No pipeline execution (the executor is
 * faked); the real executor is exercised by the integration test.
 */
class JIPipeRunJobTests {

    private static JIPipeRunRequest request() {
        return requestIn(null);
    }

    /**
     * Creates a real (empty) project file inside {@code root} so submit-time materialization
     * succeeds, and returns a request pointing at it. {@code root == null} keeps a nonexistent
     * path (usable only where materialization is not reached).
     */
    private static JIPipeRunRequest requestIn(Path root) {
        if (root == null) {
            return JIPipeRunRequest.builder(JIPipeRunProjectSource.forPath(Path.of("nonexistent.jip"))).build();
        }
        try {
            Path projectFile = root.resolve("proj.jip");
            java.nio.file.Files.writeString(projectFile, "{}");
            return JIPipeRunRequest.builder(JIPipeRunProjectSource.forPath(projectFile)).build();
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
    }

    // ===== state machine =====

    @Test
    void legalTransitionsAreAccepted() {
        assertDoesNotThrow(() -> JIPipeRunJob.create(request()).withState(JIPipeRunJobState.RUNNING, java.time.Instant.now()));
        assertDoesNotThrow(() -> JIPipeRunJob.create(request()).withState(JIPipeRunJobState.CANCELED, java.time.Instant.now()));
    }

    @Test
    void illegalTransitionsAreRejected() {
        JIPipeRunJob job = JIPipeRunJob.create(request());
        assertThrows(IllegalStateException.class,
                () -> job.withState(JIPipeRunJobState.SUCCEEDED, java.time.Instant.now()));
        JIPipeRunJob succeeded = job.withState(JIPipeRunJobState.RUNNING, java.time.Instant.now())
                .withState(JIPipeRunJobState.SUCCEEDED, java.time.Instant.now());
        assertThrows(IllegalStateException.class,
                () -> succeeded.withState(JIPipeRunJobState.FAILED, java.time.Instant.now()));
        assertThrows(IllegalStateException.class,
                () -> succeeded.withState(JIPipeRunJobState.RUNNING, java.time.Instant.now()));
    }

    @Test
    void terminalStatesStampFinishedAtAndClearCancelFlag() {
        JIPipeRunJob job = JIPipeRunJob.create(request())
                .withState(JIPipeRunJobState.RUNNING, java.time.Instant.now())
                .withCancelRequested(true);
        assertTrue(job.isCancelRequested());
        JIPipeRunJob canceled = job.withState(JIPipeRunJobState.CANCELED, java.time.Instant.now());
        assertNotNull(canceled.getFinishedAt());
        assertFalse(canceled.isCancelRequested());
    }

    @Test
    void snapshotsAreImmutableAndEqualByIdAndFields() {
        JIPipeRunJob job = JIPipeRunJob.create(request());
        JIPipeRunJob running = job.withState(JIPipeRunJobState.RUNNING, java.time.Instant.now());
        assertNotSame(job, running);
        assertEquals(job.getId(), running.getId());
        assertNotEquals(job, running);
    }

    @Test
    void inputArtifactNamesRejectTraversalAndAbsolutePaths() {
        assertDoesNotThrow(() -> JIPipeRunInputArtifact.fromPath("raw/0001.png", "/data/x"));
        assertThrows(IllegalArgumentException.class, () -> JIPipeRunInputArtifact.fromPath("../escape.png", "/data/x"));
        assertThrows(IllegalArgumentException.class, () -> JIPipeRunInputArtifact.fromPath("/absolute.png", "/data/x"));
        assertThrows(IllegalArgumentException.class, () -> JIPipeRunInputArtifact.fromPath("a//b.png", "/data/x"));
        assertThrows(IllegalArgumentException.class, () -> JIPipeRunInputArtifact.fromPath("a/./b.png", "/data/x"));
        assertThrows(IllegalArgumentException.class, () -> JIPipeRunInputArtifact.fromPath("", "/data/x"));
    }

    @Test
    void requestRejectsInvalidThreadCounts() {
        assertThrows(IllegalArgumentException.class,
                () -> JIPipeRunRequest.builder(JIPipeRunProjectSource.forPath(Path.of("x.jip"))).numThreads(0).build());
    }

    // ===== store round-trip =====

    @Test
    void storeRoundTripPreservesJob() throws Exception {
        Path root = java.nio.file.Files.createTempDirectory("jipipe-run-store-test");
        try {
            FileJIPipeRunJobStore store = new FileJIPipeRunJobStore(root);
            JIPipeRunRequest request = JIPipeRunRequest.builder(JIPipeRunProjectSource.forPath(Path.of("/data/proj.jip")))
                    .parameter("node-uuid/variables/thresholds", "[0.1,0.5]")
                    .userPath("raw", "/data/raw")
                    .label("jast-task", "task-42")
                    .numThreads(4)
                    .storeToDisk(JIPipeRunStoreToDisk.ONLY_COMPARTMENT_OUTPUTS)
                    .input(JIPipeRunInputArtifact.fromPath("metadata.csv", "/data/metadata.csv"))
                    .build();
            JIPipeRunJob job = JIPipeRunJob.create(request)
                    .withState(JIPipeRunJobState.RUNNING, java.time.Instant.now())
                    .withState(JIPipeRunJobState.FAILED, java.time.Instant.now())
                    .withResult(new JIPipeRunResult("run-uuid-1",
                            List.of(new JIPipeRunOutputArtifact("a", "out/result.csv", "table", 12, "deadbeef")),
                            "boom"), "boom");
            store.save(job);

            JIPipeRunJob loaded = store.load(job.getId());
            assertEquals(job, loaded);

            JIPipeRunJob restored = store.load(job.getId());
            assertEquals(JIPipeRunJobState.FAILED, restored.getState());
            assertEquals("boom", restored.getFailure());
            assertEquals("run-uuid-1", restored.getResult().getRunUuid());
            assertEquals(1, restored.getResult().getArtifacts().size());
            assertEquals("[0.1,0.5]", restored.getRequest().getParameters().get("node-uuid/variables/thresholds"));
            assertEquals("task-42", restored.getRequest().getLabels().get("jast-task"));
            assertEquals(JIPipeRunStoreToDisk.ONLY_COMPARTMENT_OUTPUTS, restored.getRequest().getStoreToDisk());
            assertEquals(1, restored.getRequest().getInputs().size());
        } finally {
            deleteRecursively(root);
        }
    }

    @Test
    void storeSkipsCorruptRecords() throws Exception {
        Path root = java.nio.file.Files.createTempDirectory("jipipe-run-store-test");
        try {
            FileJIPipeRunJobStore store = new FileJIPipeRunJobStore(root);
            store.save(JIPipeRunJob.create(request()));
            Path brokenDir = root.resolve("jobs").resolve("broken-job");
            java.nio.file.Files.createDirectories(brokenDir);
            java.nio.file.Files.writeString(brokenDir.resolve("job.json"), "{ not json");
            assertEquals(1, store.loadAll().size());
        } finally {
            deleteRecursively(root);
        }
    }

    // ===== manager lifecycle =====

    @Test
    void managerRunsJobToSuccess() throws Exception {
        Path root = java.nio.file.Files.createTempDirectory("jipipe-run-mgr-test");
        try {
            CountDownLatch executed = new CountDownLatch(1);
            JIPipeRunJobExecutor fake = new JIPipeRunJobExecutor() {
                @Override
                public JIPipeRunJobOutcome execute(JIPipeRunJob job, Path jobDir) {
                    executed.countDown();
                    return JIPipeRunJobOutcome.success("run-uuid-x");
                }

                @Override
                public List<JIPipeRunOutputArtifact> listArtifacts(JIPipeRunJob job, Path jobDir) {
                    return List.of(new JIPipeRunOutputArtifact("a", "out.csv", "table", 3, "ff"));
                }
            };
            JIPipeRunJobManager manager = new JIPipeRunJobManager(root, fake, 1);
            manager.initialize();
            JIPipeRunJob job = manager.submit(requestIn(root), null);

            assertTrue(executed.await(10, TimeUnit.SECONDS));
            awaitTerminal(manager, job.getId());
            assertEquals(JIPipeRunJobState.SUCCEEDED, manager.get(job.getId()).getState());
            assertEquals("run-uuid-x", manager.get(job.getId()).getResult().getRunUuid());
            assertEquals(1, manager.get(job.getId()).getResult().getArtifacts().size());
            manager.close();
        } finally {
            deleteRecursively(root);
        }
    }

    @Test
    void cancelOfQueuedJobCancelsImmediatelyWithoutExecuting() throws Exception {
        Path root = java.nio.file.Files.createTempDirectory("jipipe-run-mgr-test");
        try {
            AtomicInteger executions = new AtomicInteger();
            CountDownLatch blockFirst = new CountDownLatch(1);
            JIPipeRunJobExecutor fake = new JIPipeRunJobExecutor() {
                @Override
                public JIPipeRunJobOutcome execute(JIPipeRunJob job, Path jobDir) throws InterruptedException {
                    executions.incrementAndGet();
                    blockFirst.await(10, TimeUnit.SECONDS);
                    return JIPipeRunJobOutcome.success("u");
                }

                @Override
                public List<JIPipeRunOutputArtifact> listArtifacts(JIPipeRunJob job, Path jobDir) {
                    return List.of();
                }
            };
            JIPipeRunJobManager manager = new JIPipeRunJobManager(root, fake, 1);
            manager.initialize();
            JIPipeRunJob first = manager.submit(requestIn(root), null);
            JIPipeRunJob second = manager.submit(requestIn(root), null);
            assertEquals(JIPipeRunJobState.QUEUED, manager.get(second.getId()).getState());

            JIPipeRunJob canceled = manager.cancel(second.getId());
            assertEquals(JIPipeRunJobState.CANCELED, canceled.getState());

            blockFirst.countDown();
            awaitTerminal(manager, first.getId());
            assertEquals(1, executions.get());
            assertEquals(JIPipeRunJobState.CANCELED, manager.get(second.getId()).getState());
            manager.close();
        } finally {
            deleteRecursively(root);
        }
    }

    @Test
    void cancelOfRunningJobInterruptsWorker() throws Exception {
        Path root = java.nio.file.Files.createTempDirectory("jipipe-run-mgr-test");
        try {
            CountDownLatch workerStarted = new CountDownLatch(1);
            JIPipeRunJobExecutor fake = new JIPipeRunJobExecutor() {
                @Override
                public JIPipeRunJobOutcome execute(JIPipeRunJob job, Path jobDir) throws InterruptedException {
                    workerStarted.countDown();
                    Thread.sleep(60_000);
                    return JIPipeRunJobOutcome.success("u");
                }

                @Override
                public List<JIPipeRunOutputArtifact> listArtifacts(JIPipeRunJob job, Path jobDir) {
                    return List.of();
                }
            };
            JIPipeRunJobManager manager = new JIPipeRunJobManager(root, fake, 1);
            manager.initialize();
            JIPipeRunJob job = manager.submit(requestIn(root), null);
            assertTrue(workerStarted.await(10, TimeUnit.SECONDS));

            JIPipeRunJob snapshot = manager.cancel(job.getId());
            assertEquals(JIPipeRunJobState.RUNNING, snapshot.getState());
            assertTrue(snapshot.isCancelRequested());

            awaitTerminal(manager, job.getId());
            assertEquals(JIPipeRunJobState.CANCELED, manager.get(job.getId()).getState());
            manager.close();
        } finally {
            deleteRecursively(root);
        }
    }

    @Test
    void idempotencyKeyReturnsSameJob() throws Exception {
        Path root = java.nio.file.Files.createTempDirectory("jipipe-run-mgr-test");
        try {
            JIPipeRunJobExecutor fake = new JIPipeRunJobExecutor() {
                @Override
                public JIPipeRunJobOutcome execute(JIPipeRunJob job, Path jobDir) {
                    return JIPipeRunJobOutcome.success("u");
                }

                @Override
                public List<JIPipeRunOutputArtifact> listArtifacts(JIPipeRunJob job, Path jobDir) {
                    return List.of();
                }
            };
            JIPipeRunJobManager manager = new JIPipeRunJobManager(root, fake, 1);
            manager.initialize();
            JIPipeRunJob first = manager.submit(requestIn(root), "client-key-1");
            JIPipeRunJob second = manager.submit(requestIn(root), "client-key-1");
            assertEquals(first.getId(), second.getId());
            JIPipeRunJob other = manager.submit(requestIn(root), "client-key-2");
            assertNotEquals(first.getId(), other.getId());
            manager.close();
        } finally {
            deleteRecursively(root);
        }
    }

    @Test
    void restartReclaimsRunningToFailedAndRequeuesQueued() throws Exception {
        Path root = java.nio.file.Files.createTempDirectory("jipipe-run-mgr-test");
        try {
            // Simulate a previous process: a RUNNING and a QUEUED job persisted directly.
            FileJIPipeRunJobStore store = new FileJIPipeRunJobStore(root);
            JIPipeRunRequest request = requestIn(root);
            JIPipeRunJob running = JIPipeRunJob.create(request).withState(JIPipeRunJobState.RUNNING, java.time.Instant.now());
            JIPipeRunJob queued = JIPipeRunJob.create(request);
            store.save(running);
            store.save(queued);

            CountDownLatch latch = new CountDownLatch(1);
            JIPipeRunJobExecutor fake = new JIPipeRunJobExecutor() {
                @Override
                public JIPipeRunJobOutcome execute(JIPipeRunJob job, Path jobDir) {
                    latch.countDown();
                    return JIPipeRunJobOutcome.success("u");
                }

                @Override
                public List<JIPipeRunOutputArtifact> listArtifacts(JIPipeRunJob job, Path jobDir) {
                    return List.of();
                }
            };
            JIPipeRunJobManager manager = new JIPipeRunJobManager(root, store, fake, 1);
            int requeued = manager.initialize();
            assertEquals(1, requeued);

            JIPipeRunJob reclaimed = manager.get(running.getId());
            assertEquals(JIPipeRunJobState.FAILED, reclaimed.getState());
            assertEquals("interrupted by server shutdown", reclaimed.getFailure());

            assertTrue(latch.await(10, TimeUnit.SECONDS));
            awaitTerminal(manager, queued.getId());
            assertEquals(JIPipeRunJobState.SUCCEEDED, manager.get(queued.getId()).getState());
            manager.close();
        } finally {
            deleteRecursively(root);
        }
    }

    @Test
    void closedManagerRejectsSubmissions() throws Exception {
        Path root = java.nio.file.Files.createTempDirectory("jipipe-run-mgr-test");
        try {
            JIPipeRunJobExecutor fake = new JIPipeRunJobExecutor() {
                @Override
                public JIPipeRunJobOutcome execute(JIPipeRunJob job, Path jobDir) {
                    return JIPipeRunJobOutcome.success("u");
                }

                @Override
                public List<JIPipeRunOutputArtifact> listArtifacts(JIPipeRunJob job, Path jobDir) {
                    return List.of();
                }
            };
            JIPipeRunJobManager manager = new JIPipeRunJobManager(root, fake, 1);
            manager.initialize();
            manager.close();
            assertThrows(JIPipeRunManagerClosedException.class, () -> manager.submit(request(), null));
        } finally {
            deleteRecursively(root);
        }
    }

    // ===== helpers =====

    private static void awaitTerminal(JIPipeRunJobManager manager, String jobId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            if (manager.find(jobId).map(job -> job.getState().isTerminal()).orElse(true)) {
                return;
            }
            Thread.sleep(20);
        }
        fail("Job " + jobId + " did not reach a terminal state in time: "
                + manager.find(jobId).map(Object::toString).orElse("gone"));
    }

    private static void deleteRecursively(Path root) throws java.io.IOException {
        try (var paths = java.nio.file.Files.walk(root)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    java.nio.file.Files.deleteIfExists(p);
                } catch (java.io.IOException ignored) {
                }
            });
        }
    }
}