package org.hkijena.jipipe.api.automation;

import org.hkijena.jipipe.api.run.JIPipeQueuedRunnableExecutor;
import org.hkijena.jipipe.api.run.JIPipeRunnable;

/**
 * Bridges an {@link InstrumentationJob} to the desktop run queue lifecycle.
 * <p>
 * Automation-triggered work that a user would normally launch by clicking
 * (cache updates, pipeline runs) is enqueued on the shared
 * {@link JIPipeQueuedRunnableExecutor}. Every run indicator (queue spinner,
 * run/log button, logger panel) and the run dialogs listen to that queue's
 * {@link JIPipeRunnable} events; the job mirrors the run's status so
 * {@code get_job_status} and {@code cancel_job} stay accurate.
 * <p>
 * Registration MUST happen before the run is enqueued: the executor starts an
 * enqueued run synchronously when its queue is empty, so the started event can
 * fire while {@code enqueue()} is still on the stack - a later subscription
 * would miss it.
 * <p>
 * The executor re-emits the worker events of every run unconditionally, so the
 * listeners filter by run identity (the shared queue also carries unrelated
 * runs) and unsubscribe on the first terminal event.
 */
public final class AutomationRunQueue {

    private AutomationRunQueue() {
    }

    /**
     * Registers the job with the executor lifecycle of the given run and arms
     * the job cancellation handler ({@link JIPipeQueuedRunnableExecutor#cancel}
     * supports queued and running runs). Call this BEFORE enqueueing the run.
     *
     * @param job      the job that mirrors the run's lifecycle
     * @param run      the run about to be enqueued
     * @param executor the executor the run is enqueued on
     */
    public static void wireJobToExecutorLifecycle(InstrumentationJob job, JIPipeRunnable run,
                                                  JIPipeQueuedRunnableExecutor executor) {
        job.setCancellationHandler(() -> executor.cancel(run));
        final JIPipeRunnable.StartedEventListener[] started = new JIPipeRunnable.StartedEventListener[1];
        final JIPipeRunnable.FinishedEventListener[] finished = new JIPipeRunnable.FinishedEventListener[1];
        final JIPipeRunnable.InterruptedEventListener[] interrupted = new JIPipeRunnable.InterruptedEventListener[1];
        started[0] = event -> {
            if (event.getRun() == run) {
                job.setStatus(InstrumentationJobStatus.RUNNING);
            }
        };
        finished[0] = event -> {
            if (event.getRun() != run) {
                return;
            }
            unsubscribeRunLifecycle(executor, started[0], finished[0], interrupted[0]);
            if (isActive(job)) {
                job.complete(null);
            }
        };
        interrupted[0] = event -> {
            if (event.getRun() != run) {
                return;
            }
            unsubscribeRunLifecycle(executor, started[0], finished[0], interrupted[0]);
            if (isActive(job)) {
                Throwable exception = event.getException();
                String message = exception == null ? "Run failed"
                        : exception.getMessage() != null ? exception.getMessage() : exception.toString();
                // Surface the run failure in the job's progress store (the
                // automation layer's shared per-project chain): get_errors
                // reports it from there. The job error alone is only visible
                // via get_job_status.
                job.getProgressInfo().log(exception != null ? exception : new RuntimeException(message));
                job.fail(message);
            }
        };
        executor.getStartedEventEmitter().subscribe(started[0]);
        executor.getFinishedEventEmitter().subscribe(finished[0]);
        executor.getInterruptedEventEmitter().subscribe(interrupted[0]);
    }

    /**
     * The listeners must be removed on the first terminal event: they would
     * otherwise fire for future runs of other jobs (the emitters are shared
     * per executor). Unsubscribing from within a listener is safe: the emitter
     * iterates a copy.
     */
    private static void unsubscribeRunLifecycle(JIPipeQueuedRunnableExecutor executor,
                                                JIPipeRunnable.StartedEventListener started,
                                                JIPipeRunnable.FinishedEventListener finished,
                                                JIPipeRunnable.InterruptedEventListener interrupted) {
        executor.getStartedEventEmitter().unsubscribe(started);
        executor.getFinishedEventEmitter().unsubscribe(finished);
        executor.getInterruptedEventEmitter().unsubscribe(interrupted);
    }

    private static boolean isActive(InstrumentationJob job) {
        return job.getStatus() == InstrumentationJobStatus.PENDING
                || job.getStatus() == InstrumentationJobStatus.RUNNING;
    }
}