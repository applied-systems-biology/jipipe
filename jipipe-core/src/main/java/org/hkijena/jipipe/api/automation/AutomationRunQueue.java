package org.hkijena.jipipe.api.automation;

import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.run.JIPipeQueuedRunnableExecutor;
import org.hkijena.jipipe.api.run.JIPipeRunnable;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportEntry;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportEntryLevel;
import org.hkijena.jipipe.api.validation.JIPipeValidationRuntimeException;
import org.hkijena.jipipe.utils.StringUtils;

import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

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
     * The target node UUIDs of the in-flight automation runs, keyed by job
     * id. Registered by the run entry points (enqueueAsDesktopRun, the cache
     * run services) BEFORE the run is enqueued and removed when the run
     * reaches a terminal event, so query_data can tell an agent that the
     * cached data it reads is about to be replaced (the stale-read the
     * blob-analysis agent session misread).
     */
    private static final ConcurrentHashMap<String, Set<UUID>> IN_FLIGHT_RUN_TARGETS = new ConcurrentHashMap<>();

    /**
     * Registers the target node UUIDs of an automation run's job. Call BEFORE
     * the run is enqueued; the registry entry is removed when the run reaches
     * a terminal event (the same listeners that mirror the job lifecycle).
     */
    public static void registerRunTargets(String jobId, Collection<UUID> targets) {
        if (targets == null || targets.isEmpty()) {
            return;
        }
        IN_FLIGHT_RUN_TARGETS.put(jobId, Set.copyOf(targets));
    }

    /**
     * Removes the registry entry of a job (public for tests that simulate
     * registrations without a run lifecycle).
     */
    public static void unregisterRunTargets(String jobId) {
        IN_FLIGHT_RUN_TARGETS.remove(jobId);
    }

    /**
     * The job ids of the in-flight automation runs that cover the given node.
     */
    public static Set<String> inFlightJobsFor(UUID nodeUUID) {
        if (IN_FLIGHT_RUN_TARGETS.isEmpty() || nodeUUID == null) {
            return Set.of();
        }
        Set<String> result = new HashSet<>();
        for (Map.Entry<String, Set<UUID>> entry : IN_FLIGHT_RUN_TARGETS.entrySet()) {
            if (entry.getValue().contains(nodeUUID)) {
                result.add(entry.getKey());
            }
        }
        return result;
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
            IN_FLIGHT_RUN_TARGETS.remove(job.getId());
            if (isActive(job)) {
                job.complete(null);
            }
        };
        interrupted[0] = event -> {
            if (event.getRun() != run) {
                return;
            }
            unsubscribeRunLifecycle(executor, started[0], finished[0], interrupted[0]);
            IN_FLIGHT_RUN_TARGETS.remove(job.getId());
            if (isActive(job)) {
                Throwable exception = event.getException();
                String message;
                // A validation failure carries the actual problem (which node,
                // what to fix) in its report: the message chain alone is the
                // class-name chain the bar-plot agent session had to decode.
                // The report can sit in a CAUSE: JIPipeGraphRun wraps node
                // failures (a validation exception inside a validation
                // exception inside the RuntimeException it rethrows), so the
                // cause chain is walked to the nearest validation exception.
                JIPipeValidationRuntimeException validationException = findValidationException(exception);
                if (validationException != null) {
                    reportValidationEntries(job.getProgressInfo(), validationException.getReport());
                    message = describeValidationReport(validationException.getReport());
                    if (message == null) {
                        message = describeExceptionMessage(exception);
                    }
                } else {
                    message = describeExceptionMessage(exception);
                }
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
     * Walks the exception chain (this exception, then its causes) to the
     * nearest {@link JIPipeValidationRuntimeException}, whose report carries
     * the readable failure description.
     */
    private static JIPipeValidationRuntimeException findValidationException(Throwable exception) {
        Throwable current = exception;
        while (current != null) {
            if (current instanceof JIPipeValidationRuntimeException validationException) {
                return validationException;
            }
            current = current.getCause() != current ? current.getCause() : null;
        }
        return null;
    }

    /**
     * A readable message for a failure without a validation report: the top
     * message, else the first cause message, else the class-name chain. A
     * RuntimeException that was created from a cause carries the cause's
     * toString as its own message, so the first cause message is the readable
     * fallback.
     */
    private static String describeExceptionMessage(Throwable exception) {
        if (exception == null) {
            return "Run failed";
        }
        Throwable current = exception;
        while (current != null) {
            if (current.getMessage() != null && !current.getMessage().isBlank()) {
                return current.getMessage();
            }
            current = current.getCause() != current ? current.getCause() : null;
        }
        return exception.toString();
    }

    /**
     * The desktop run-parity gate: decides whether a run may proceed, exactly
     * the check the desktop run manager makes before a user-triggered run.
     * ERROR entries refuse the run (the job fails with a readable summary and
     * every entry logged into the job's progress store, so get_errors carries
     * the report); WARNING entries are advisory: they are logged but do not
     * block agent workflows.
     *
     * @param job    the job of the run; failed in place when refused
     * @param report the validation report of the run targets
     * @return true when the run may proceed
     */
    public static boolean validateRunOrFail(InstrumentationJob job, JIPipeValidationReport report) {
        boolean hasErrors = false;
        for (JIPipeValidationReportEntry entry : report) {
            if (entry.getLevel() == JIPipeValidationReportEntryLevel.Error) {
                hasErrors = true;
            }
        }
        reportValidationEntries(job.getProgressInfo(), report);
        if (!hasErrors) {
            return true;
        }
        job.fail(describeValidationReport(report));
        return false;
    }

    /**
     * Logs every report entry as an error-level line into the progress store:
     * the readable form an agent reads through get_errors and get_log.
     */
    public static void reportValidationEntries(JIPipeProgressInfo progressInfo, JIPipeValidationReport report) {
        for (JIPipeValidationReportEntry entry : report) {
            String line = "Validation " + entry.getLevel().name().toLowerCase(Locale.ROOT)
                    + ": " + StringUtils.orElse(entry.getTitle(), "(untitled)");
            if (!StringUtils.isNullOrEmpty(entry.getExplanation())) {
                line += ". " + entry.getExplanation();
            }
            if (!StringUtils.isNullOrEmpty(entry.getSolution())) {
                line += " Solution: " + entry.getSolution();
            }
            progressInfo.error(line);
        }
    }

    /**
     * One-line summary of a validation report for a job error message: the
     * first error's title plus the count of the remaining ones.
     */
    public static String describeValidationReport(JIPipeValidationReport report) {
        String firstTitle = null;
        int errorCount = 0;
        for (JIPipeValidationReportEntry entry : report) {
            if (entry.getLevel() != JIPipeValidationReportEntryLevel.Error) {
                continue;
            }
            errorCount++;
            if (firstTitle == null) {
                firstTitle = StringUtils.orElse(entry.getTitle(), "(untitled)");
            }
        }
        if (errorCount == 0) {
            return null;
        }
        if (errorCount == 1) {
            return "Validation failed: " + firstTitle;
        }
        return "Validation failed: " + firstTitle + " (and " + (errorCount - 1) + " more)";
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