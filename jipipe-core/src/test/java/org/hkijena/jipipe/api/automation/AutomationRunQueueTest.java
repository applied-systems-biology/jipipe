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

package org.hkijena.jipipe.api.automation;

import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.run.JIPipeQueuedRunnableExecutor;
import org.hkijena.jipipe.api.run.JIPipeRunnable;
import org.hkijena.jipipe.api.run.JIPipeRunnableWorker;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The automation run bridge: automation-triggered runs travel through the same
 * shared run queue the desktop run actions use, whose {@link JIPipeRunnable}
 * lifecycle events drive every run indicator and the run/log panels. The job
 * mirrors that lifecycle so get_job_status and cancel_job stay accurate.
 * <p>
 * The tests emit the executor's lifecycle events directly (a recording stub
 * run instead of a pipeline): the contract under test is the bridge, not the
 * pipeline engine.
 */
class AutomationRunQueueTest {

    private static class StubRun implements JIPipeRunnable {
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
        public void setProgressInfo(JIPipeProgressInfo progressInfo) {
            this.progressInfo = progressInfo;
        }

        @Override
        public String getTaskLabel() {
            return "stub";
        }

        @Override
        public void run() {
            // no-op
        }
    }

    private static InstrumentationJob newJob() {
        InstrumentationJobManager jobManager = new InstrumentationJobManager(new InstrumentationEventBus(), "test");
        return jobManager.createJob("run_pipeline", "Run pipeline", new JIPipeProgressInfo());
    }

    @Test
    void theRunLifecycleDrivesTheJobStatus() {
        JIPipeQueuedRunnableExecutor executor = JIPipeQueuedRunnableExecutor.getInstance();
        InstrumentationJob job = newJob();
        StubRun run = new StubRun();
        AutomationRunQueue.wireJobToExecutorLifecycle(job, run, executor);
        assertEquals(InstrumentationJobStatus.PENDING, job.getStatus(),
                "a queued job is PENDING before its run starts");

        executor.getStartedEventEmitter().emit(new JIPipeRunnable.StartedEvent(run,
                new JIPipeRunnableWorker(run, true)));
        assertEquals(InstrumentationJobStatus.RUNNING, job.getStatus(),
                "the run's started event marks the job RUNNING");

        executor.getFinishedEventEmitter().emit(new JIPipeRunnable.FinishedEvent(
                new JIPipeRunnableWorker(run, true)));
        assertEquals(InstrumentationJobStatus.COMPLETED, job.getStatus(),
                "the run's finished event completes the job");
        assertNotNull(job.getCompletedAt());
    }

    @Test
    void anInterruptedRunFailsTheJobWithTheError() {
        JIPipeQueuedRunnableExecutor executor = JIPipeQueuedRunnableExecutor.getInstance();
        InstrumentationJob job = newJob();
        StubRun run = new StubRun();
        AutomationRunQueue.wireJobToExecutorLifecycle(job, run, executor);
        executor.getStartedEventEmitter().emit(new JIPipeRunnable.StartedEvent(run,
                new JIPipeRunnableWorker(run, true)));

        executor.getInterruptedEventEmitter().emit(new JIPipeRunnable.InterruptedEvent(
                new JIPipeRunnableWorker(run, true), new RuntimeException("disk full")));

        assertEquals(InstrumentationJobStatus.FAILED, job.getStatus(),
                "an interrupted run fails the job");
        assertEquals("disk full", job.getError());
    }

    @Test
    void unrelatedRunsDoNotCompleteTheJob() {
        JIPipeQueuedRunnableExecutor executor = JIPipeQueuedRunnableExecutor.getInstance();
        InstrumentationJob job = newJob();
        StubRun run = new StubRun();
        StubRun other = new StubRun();
        AutomationRunQueue.wireJobToExecutorLifecycle(job, run, executor);

        executor.getFinishedEventEmitter().emit(new JIPipeRunnable.FinishedEvent(
                new JIPipeRunnableWorker(other, true)));
        executor.getStartedEventEmitter().emit(new JIPipeRunnable.StartedEvent(other,
                new JIPipeRunnableWorker(other, true)));

        assertEquals(InstrumentationJobStatus.PENDING, job.getStatus(),
                "the shared queue carries unrelated runs; their events must not drive this job");
    }

    @Test
    void cancelCancelsTheJobAndItsProgressHandle() {
        JIPipeQueuedRunnableExecutor executor = JIPipeQueuedRunnableExecutor.getInstance();
        InstrumentationJob job = newJob();
        StubRun run = new StubRun();
        AutomationRunQueue.wireJobToExecutorLifecycle(job, run, executor);

        job.cancel();

        assertEquals(InstrumentationJobStatus.CANCELLED, job.getStatus());
        assertTrue(job.getProgressInfo().isCancelled(),
                "cancel_job must cancel the shared progress handle so the run stops");
    }
}