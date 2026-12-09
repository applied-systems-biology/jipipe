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
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the lifecycle behaviors added by #1448: the executor cancel hook
 * (the run's progress-info cancellation path, which also terminates child process trees),
 * draining shutdown ({@code close(Duration)}), and retention sweeping.
 */
class JIPipeRunLifecycleTests {

    @TempDir
    Path storage;

    /**
     * Executor that blocks in execute() until released and records the cancel hook.
     */
    private static class BlockingExecutor implements JIPipeRunJobExecutor {
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicBoolean cancelHookCalled = new AtomicBoolean(false);

        @Override
        public JIPipeRunJobOutcome execute(JIPipeRunJob job, Path jobDir) throws InterruptedException {
            release.await(30, TimeUnit.SECONDS);
            return JIPipeRunJobOutcome.success("u");
        }

        @Override
        public List<JIPipeRunOutputArtifact> listArtifacts(JIPipeRunJob job, Path jobDir) {
            return List.of();
        }

        @Override
        public void cancel(JIPipeRunJob job) {
            cancelHookCalled.set(true);
        }
    }

    private static JIPipeRunRequest requestIn(Path root) {
        try {
            Path project = root.resolve("proj.jip");
            Files.writeString(project, "{}");
            return JIPipeRunRequest.builder(JIPipeRunProjectSource.forPath(project)).build();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static void awaitTerminal(JIPipeRunJobManager manager, String jobId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 30_000;
        while (!manager.get(jobId).getState().isTerminal()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("job did not finish in time");
            }
            Thread.sleep(10);
        }
    }

    // ===== cancel hook =====

    @Test
    void cancelOfRunningJobReachesTheExecutorCancelHook() throws Exception {
        BlockingExecutor executor = new BlockingExecutor();
        JIPipeRunJobManager manager = new JIPipeRunJobManager(storage, executor, 1);
        manager.initialize();
        JIPipeRunJob job = manager.submit(requestIn(storage), null);

        // wait until running
        long deadline = System.currentTimeMillis() + 10_000;
        while (manager.get(job.getId()).getState() != JIPipeRunJobState.RUNNING) {
            assertTrue(System.currentTimeMillis() < deadline, "job never started");
            Thread.sleep(10);
        }

        manager.cancel(job.getId());
        assertTrue(executor.cancelHookCalled.get(), "cancel must reach the executor "
                + "(the run's progress-info cancellation, which also kills child processes)");

        executor.release.countDown();
        awaitTerminal(manager, job.getId());
        assertEquals(JIPipeRunJobState.CANCELED, manager.get(job.getId()).getState());
        manager.close();
    }

    // ===== draining shutdown =====

    @Test
    void cancelRightAfterDispatchSettlesEvenIfTheWorkerNeverStarted() throws Exception {
        // Regression (found by the full suite under load): a job is marked RUNNING at dispatch
        // but its worker task may still be queued. Canceling must settle it to CANCELED even if
        // the worker task is dropped before it ever runs; otherwise the job and its worker
        // slot leak forever.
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
        JIPipeRunJobManager manager = new JIPipeRunJobManager(storage, fake, 1);
        manager.initialize();
        try {
            for (int i = 0; i < 200; i++) {
                java.nio.file.Files.createDirectories(storage.resolve("round-" + i));
                JIPipeRunJob job = manager.submit(requestIn(storage.resolve("round-" + i)), null);
                manager.cancel(job.getId()); // dispatch happens inside submit; this may race the worker

                long deadline = System.currentTimeMillis() + 10_000;
                while (!manager.get(job.getId()).getState().isTerminal()) {
                    assertTrue(System.currentTimeMillis() < deadline,
                            "job " + job.getId() + " was left in " + manager.get(job.getId()).getState());
                    Thread.sleep(5);
                }
                assertEquals(JIPipeRunJobState.CANCELED, manager.get(job.getId()).getState());
            }
        } finally {
            workerStarted.countDown();
            manager.close();
        }
    }

    @Test
    void closedPoolNeverLeaksAWorkerSlotOnACancelRace() throws Exception {
        // A cancel that hits a dropped-worker job must not keep the pool from terminating.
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
        JIPipeRunJobManager manager = new JIPipeRunJobManager(storage, fake, 1);
        manager.initialize();
        JIPipeRunJob job = manager.submit(requestIn(storage), null);
        manager.cancel(job.getId());
        workerStarted.countDown();

        long start = System.currentTimeMillis();
        manager.close(Duration.ZERO);
        long elapsed = System.currentTimeMillis() - start;

        assertEquals(JIPipeRunJobState.CANCELED, manager.get(job.getId()).getState());
        assertTrue(elapsed < 10_000, "close must not wait on a leaked worker, took " + elapsed + " ms");
    }

    @Test
    void closeWithDrainWaitsForRunningJobsToFinish() throws Exception {
        // The executor finishes quickly on its own; a drain shutdown must let it succeed
        // instead of canceling it.
        class FinishingExecutor implements JIPipeRunJobExecutor {
            @Override
            public JIPipeRunJobOutcome execute(JIPipeRunJob job, Path jobDir) throws InterruptedException {
                Thread.sleep(300);
                return JIPipeRunJobOutcome.success("u");
            }

            @Override
            public List<JIPipeRunOutputArtifact> listArtifacts(JIPipeRunJob job, Path jobDir) {
                return List.of();
            }
        }
        JIPipeRunJobManager manager = new JIPipeRunJobManager(storage, new FinishingExecutor(), 1);
        manager.initialize();
        JIPipeRunJob job = manager.submit(requestIn(storage), null);

        manager.close(Duration.ofSeconds(10));

        assertEquals(JIPipeRunJobState.SUCCEEDED, manager.get(job.getId()).getState(),
                "a drain shutdown lets running jobs finish");
        assertFalse(manager.isAcceptingSubmissions());
    }

    @Test
    void closeWithDrainCancelsRunningJobsAfterTheTimeout() throws Exception {
        BlockingExecutor executor = new BlockingExecutor();
        JIPipeRunJobManager manager = new JIPipeRunJobManager(storage, executor, 1);
        manager.initialize();
        JIPipeRunJob job = manager.submit(requestIn(storage), null);
        long deadline = System.currentTimeMillis() + 10_000;
        while (manager.get(job.getId()).getState() != JIPipeRunJobState.RUNNING) {
            assertTrue(System.currentTimeMillis() < deadline, "job never started");
            Thread.sleep(10);
        }

        long start = System.currentTimeMillis();
        manager.close(Duration.ofMillis(250));
        long elapsed = System.currentTimeMillis() - start;

        assertEquals(JIPipeRunJobState.CANCELED, manager.get(job.getId()).getState(),
                "after the drain timeout the job is canceled");
        assertTrue(elapsed < 15_000, "close must return after the timeout, took " + elapsed + " ms");
        executor.release.countDown();
    }

    @Test
    void closeWithDrainCancelsQueuedJobsImmediately() throws Exception {
        BlockingExecutor executor = new BlockingExecutor();
        JIPipeRunJobManager manager = new JIPipeRunJobManager(storage, executor, 1);
        manager.initialize();
        JIPipeRunJob first = manager.submit(requestIn(storage), null);
        JIPipeRunJob second = manager.submit(requestIn(storage), null);
        assertEquals(JIPipeRunJobState.QUEUED, manager.get(second.getId()).getState());

        // close() drains in this thread's view; from the outside, the queued job must flip
        // to CANCELED right away (while the drain still waits for the running job).
        Thread closer = new Thread(() -> manager.close(Duration.ofSeconds(10)));
        closer.start();
        try {
            long deadline = System.currentTimeMillis() + 5_000;
            while (manager.get(second.getId()).getState() != JIPipeRunJobState.CANCELED) {
                assertTrue(System.currentTimeMillis() < deadline, "queued job was not canceled during drain");
                Thread.sleep(10);
            }
            assertEquals(JIPipeRunJobState.RUNNING, manager.get(first.getId()).getState(),
                    "the drain is still waiting for the running job");
        } finally {
            executor.release.countDown();
            closer.join(30_000);
        }

        assertEquals(JIPipeRunJobState.SUCCEEDED, manager.get(first.getId()).getState(),
                "the drain let the running job finish");
    }

    @Test
    void closeWithoutDrainCancelsRunningJobsImmediately() throws Exception {
        BlockingExecutor executor = new BlockingExecutor();
        JIPipeRunJobManager manager = new JIPipeRunJobManager(storage, executor, 1);
        manager.initialize();
        JIPipeRunJob job = manager.submit(requestIn(storage), null);
        long deadline = System.currentTimeMillis() + 10_000;
        while (manager.get(job.getId()).getState() != JIPipeRunJobState.RUNNING) {
            assertTrue(System.currentTimeMillis() < deadline, "job never started");
            Thread.sleep(10);
        }

        long start = System.currentTimeMillis();
        manager.close();
        long elapsed = System.currentTimeMillis() - start;

        assertEquals(JIPipeRunJobState.CANCELED, manager.get(job.getId()).getState());
        assertTrue(elapsed < 5_000, "drain timeout 0 must not wait, took " + elapsed + " ms");
        executor.release.countDown();
    }

    // ===== retention sweeping =====

    @Test
    void sweepExpiredRemovesTerminalJobsAndTheirDirectories() throws Exception {
        JIPipeRunJobManager manager = new JIPipeRunJobManager(storage, new BlockingExecutor(), 1);
        manager.initialize();
        JIPipeRunJob job = manager.submit(requestIn(storage), null);
        manager.cancel(job.getId()); // queued -> terminal without executing
        awaitTerminal(manager, job.getId());
        assertTrue(Files.isDirectory(manager.getJobDirectory(job.getId())));

        int swept = manager.sweepExpired(Duration.ZERO);

        assertEquals(1, swept);
        assertTrue(manager.find(job.getId()).isEmpty(), "swept job is gone from the manager");
        assertFalse(Files.exists(manager.getJobDirectory(job.getId())), "swept job directory is deleted");
        manager.close();
    }

    @Test
    void sweepExpiredKeepsNonTerminalJobsAndFreshTerminalJobs() throws Exception {
        BlockingExecutor executor = new BlockingExecutor();
        JIPipeRunJobManager manager = new JIPipeRunJobManager(storage, executor, 1);
        manager.initialize();
        JIPipeRunJob running = manager.submit(requestIn(storage), null);
        JIPipeRunJob queued = manager.submit(requestIn(storage), null);
        long deadline = System.currentTimeMillis() + 10_000;
        while (manager.get(running.getId()).getState() != JIPipeRunJobState.RUNNING) {
            assertTrue(System.currentTimeMillis() < deadline, "job never started");
            Thread.sleep(10);
        }

        assertEquals(0, manager.sweepExpired(Duration.ZERO),
                "running and queued jobs are never swept");

        assertEquals(JIPipeRunJobState.RUNNING, manager.get(running.getId()).getState());
        assertEquals(JIPipeRunJobState.QUEUED, manager.get(queued.getId()).getState());
        executor.release.countDown();
        manager.close();
    }

    @Test
    void sweepExpiredRemovesUploadSessionsOfAnyState() throws Exception {
        JIPipeRunJobManager manager = new JIPipeRunJobManager(storage, new BlockingExecutor(), 1);
        manager.initialize();
        JIPipeRunUploadStore uploads = manager.getUploadStore();
        JIPipeRunUploadSession open = uploads.create();
        JIPipeRunUploadSession completed = uploads.create();
        uploads.addFile(completed.getId(), "project.jip", new java.io.ByteArrayInputStream(new byte[] {'{', '}'}));
        uploads.complete(completed.getId());
        Path openDir = storage.resolve("uploads").resolve(open.getId());

        int swept = manager.sweepExpired(Duration.ZERO);

        assertEquals(2, swept, "both the open and the completed session are expired");
        assertTrue(uploads.find(open.getId()).isEmpty());
        assertTrue(uploads.find(completed.getId()).isEmpty());
        assertFalse(Files.exists(openDir), "the session directory is deleted");
        manager.close();
    }

    @Test
    void sweepWithLargeAgeRemovesNothing() throws Exception {
        JIPipeRunJobManager manager = new JIPipeRunJobManager(storage, new BlockingExecutor(), 1);
        manager.initialize();
        JIPipeRunJob job = manager.submit(requestIn(storage), null);
        manager.cancel(job.getId());
        awaitTerminal(manager, job.getId());
        JIPipeRunUploadSession session = manager.getUploadStore().create();

        assertEquals(0, manager.sweepExpired(Duration.ofHours(24)),
                "nothing is older than 24h");

        assertTrue(manager.find(job.getId()).isPresent());
        assertTrue(manager.getUploadStore().find(session.getId()).isPresent());
        manager.close();
    }
}
