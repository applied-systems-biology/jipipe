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
import org.hkijena.jipipe.api.progress.JIPipeLogLevel;
import org.hkijena.jipipe.api.progress.JIPipeProgressRecord;
import org.hkijena.jipipe.api.run.JIPipeQueuedRunnableExecutor;
import org.hkijena.jipipe.api.run.JIPipeRunnable;
import org.hkijena.jipipe.api.run.JIPipeRunnableWorker;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationRuntimeException;
import org.hkijena.jipipe.api.validation.contexts.UnspecifiedValidationReportContext;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

    /**
     * The bar-plot failure of the blob-analysis agent session: the run failed
     * with a JIPipeValidationRuntimeException whose getMessage() is the
     * class-name chain ("JIPipeValidationRuntimeException: ...") while the
     * actual problem (which node, what to fix) lives in the carried validation
     * report. The job error must carry the report's readable content, and the
     * entries must be logged into the job's progress store so get_errors
     * shows them.
     */
    @Test
    void anInterruptedValidationRunFailsTheJobWithTheReportContent() {
        JIPipeQueuedRunnableExecutor executor = JIPipeQueuedRunnableExecutor.getInstance();
        InstrumentationJobManager jobManager = new InstrumentationJobManager(new InstrumentationEventBus(), "test");
        InstrumentationJob job = jobManager.createJob("run_node", "Run: Bar plot", new JIPipeProgressInfo());
        StubRun run = new StubRun();
        AutomationRunQueue.wireJobToExecutorLifecycle(job, run, executor);
        executor.getStartedEventEmitter().emit(new JIPipeRunnable.StartedEvent(run,
                new JIPipeRunnableWorker(run, true)));

        JIPipeValidationReport report = new JIPipeValidationReport();
        new UnspecifiedValidationReportContext().error()
                .title("Empty Group column")
                .explanation("The Group column expression is empty.")
                .solution("Select an existing column.")
                .report(report);
        JIPipeValidationRuntimeException exception = new JIPipeValidationRuntimeException(report);

        executor.getInterruptedEventEmitter().emit(new JIPipeRunnable.InterruptedEvent(
                new JIPipeRunnableWorker(run, true), exception));

        assertEquals(InstrumentationJobStatus.FAILED, job.getStatus());
        String error = job.getError();
        assertTrue(error.contains("Empty Group column"),
                "the job error must carry the report entry title, not the class-name chain: " + error);
        // The entries are in the job's progress store (get_errors renders them)
        boolean found = false;
        for (JIPipeProgressRecord record : job.getProgressInfo().getStore().readRecent(100)) {
            if (record instanceof JIPipeProgressRecord.Log logRecord
                    && logRecord.lv() >= JIPipeLogLevel.ERROR.value()
                    && logRecord.m().contains("Empty Group column")) {
                found = true;
            }
            if (record instanceof JIPipeProgressRecord.Error errorRecord
                    && errorRecord.m().contains("Empty Group column")) {
                found = true;
            }
        }
        assertTrue(found, "the report entries must be logged as error records into the job's progress store");
    }

    /**
     * The actual wrap chain of the transcript-7 plot failure: the node's
     * validation exception is wrapped by JIPipeGraphRun into a second
     * validation exception (which merges the report) and that one into a
     * plain RuntimeException whose message is only the class-name chain. The
     * interrupted handler must walk the cause chain to the nearest
     * JIPipeValidationRuntimeException instead of inspecting only the top
     * exception.
     */
    @Test
    void anInterruptedRunWithAWrappedValidationExceptionFailsTheJobWithTheReportContent() {
        JIPipeQueuedRunnableExecutor executor = JIPipeQueuedRunnableExecutor.getInstance();
        InstrumentationJob job = newJob();
        StubRun run = new StubRun();
        AutomationRunQueue.wireJobToExecutorLifecycle(job, run, executor);
        executor.getStartedEventEmitter().emit(new JIPipeRunnable.StartedEvent(run,
                new JIPipeRunnableWorker(run, true)));

        JIPipeValidationReport report = new JIPipeValidationReport();
        new UnspecifiedValidationReportContext().error()
                .title("Could not find column!")
                .explanation("You entered the expression '', but it did not yield in a column.")
                .solution("Check if the expression is correct.")
                .report(report);
        JIPipeValidationRuntimeException nodeFailure = new JIPipeValidationRuntimeException(report);
        // JIPipeGraphRun.run:271 wraps every run failure into a RuntimeException
        RuntimeException top = new RuntimeException(nodeFailure);

        executor.getInterruptedEventEmitter().emit(new JIPipeRunnable.InterruptedEvent(
                new JIPipeRunnableWorker(run, true), top));

        assertEquals(InstrumentationJobStatus.FAILED, job.getStatus());
        String error = job.getError();
        assertTrue(error.contains("Could not find column!"),
                "the job error must walk the cause chain to the validation report, not report the class-name chain: " + error);
    }

    /**
     * A failure whose exception chain carries no validation report at all must
     * still surface a readable message: a RuntimeException created from a
     * cause has the cause's toString as message, so the handler falls back to
     * the first cause message before the class-name chain.
     */
    @Test
    void anInterruptedRunWithUnreadableTopMessageFallsBackToTheCauseMessage() {
        JIPipeQueuedRunnableExecutor executor = JIPipeQueuedRunnableExecutor.getInstance();
        InstrumentationJob job = newJob();
        StubRun run = new StubRun();
        AutomationRunQueue.wireJobToExecutorLifecycle(job, run, executor);
        executor.getStartedEventEmitter().emit(new JIPipeRunnable.StartedEvent(run,
                new JIPipeRunnableWorker(run, true)));

        RuntimeException top = new RuntimeException(new IllegalStateException("the actual problem"));

        executor.getInterruptedEventEmitter().emit(new JIPipeRunnable.InterruptedEvent(
                new JIPipeRunnableWorker(run, true), top));

        assertEquals(InstrumentationJobStatus.FAILED, job.getStatus());
        String error = job.getError();
        assertTrue(error.contains("the actual problem"),
                "the job error must fall back to the cause message: " + error);
    }

    /**
     * The desktop run-parity gate: a run whose targets fail validation is
     * refused (the job fails with the report content) and no run is enqueued
     * on the shared executor.
     */
    @Test
    void theValidationGateRefusesInvalidTargetsAndLogsTheReport() {
        JIPipeValidationReport report = new JIPipeValidationReport();
        new UnspecifiedValidationReportContext().error()
                .title("Node is invalid")
                .explanation("By test design.")
                .report(report);
        InstrumentationJobManager jobManager = new InstrumentationJobManager(new InstrumentationEventBus(), "test");
        InstrumentationJob job = jobManager.createJob("run_node", "Run: test", new JIPipeProgressInfo());

        boolean proceed = AutomationRunQueue.validateRunOrFail(job, report);

        assertFalse(proceed, "an error report must refuse the run");
        assertEquals(InstrumentationJobStatus.FAILED, job.getStatus());
        assertTrue(job.getError().contains("Node is invalid"),
                "the refusal message carries the entry title: " + job.getError());
    }

    @Test
    void theValidationGateAllowsWarningReports() {
        // Warnings are advisory: the desktop errors panel shows them, but the
        // agent workflows must not be blocked by them
        JIPipeValidationReport report = new JIPipeValidationReport();
        new UnspecifiedValidationReportContext().warning()
                .title("Advisory")
                .explanation("A warning.")
                .report(report);
        InstrumentationJobManager jobManager = new InstrumentationJobManager(new InstrumentationEventBus(), "test");
        InstrumentationJob job = jobManager.createJob("run_node", "Run: test", new JIPipeProgressInfo());

        boolean proceed = AutomationRunQueue.validateRunOrFail(job, report);

        assertTrue(proceed, "a warning-only report must not refuse the run");
        assertEquals(InstrumentationJobStatus.PENDING, job.getStatus());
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