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

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A run job as seen by clients: an id, a state, the request as submitted, timestamps, and the
 * terminal result.
 * <p>
 * Immutable. The {@link JIPipeRunJobManager} keeps the mutable copy and publishes snapshots,
 * so a snapshot handed to a client can never change underneath it. State changes go through
 * {@link #withState(JIPipeRunJobState, Instant)}, which enforces
 * {@link JIPipeRunJobState#isLegalTransition(JIPipeRunJobState, JIPipeRunJobState)}.
 * <p>
 * {@code cancelRequested} is intentionally derived on read (see {@link #isCancelRequested()})
 * instead of being stored, so it cannot contradict the state machine.
 */
public final class JIPipeRunJob {

    /**
     * Schema version of the persisted and wire representation; bump on breaking changes.
     */
    public static final int SCHEMA_VERSION = 1;

    private final String id;
    private final int schemaVersion;
    private final JIPipeRunJobState state;
    private final JIPipeRunRequest request;
    private final Instant createdAt;
    private final Instant startedAt;
    private final Instant finishedAt;
    private final JIPipeRunResult result;
    private final String failure;
    private final boolean cancelRequested;

    private JIPipeRunJob(String id, int schemaVersion, JIPipeRunJobState state, JIPipeRunRequest request,
                         Instant createdAt, Instant startedAt, Instant finishedAt,
                         JIPipeRunResult result, String failure, boolean cancelRequested) {
        this.id = id;
        this.schemaVersion = schemaVersion;
        this.state = state;
        this.request = request;
        this.createdAt = createdAt;
        this.startedAt = startedAt;
        this.finishedAt = finishedAt;
        this.result = result;
        this.failure = failure;
        this.cancelRequested = cancelRequested;
    }

    /**
     * @param request the request
     * @return a new job in state {@link JIPipeRunJobState#QUEUED} with a fresh id
     */
    public static JIPipeRunJob create(JIPipeRunRequest request) {
        return new JIPipeRunJob(UUID.randomUUID().toString(), SCHEMA_VERSION, JIPipeRunJobState.QUEUED,
                Objects.requireNonNull(request, "request"), Instant.now(), null, null, null, null, false);
    }

    /**
     * Restores a persisted job. Used by the job store; does not re-validate transitions because
     * a persisted record is the outcome of a transition that already happened.
     */
    public static JIPipeRunJob restore(String id, int schemaVersion, JIPipeRunJobState state,
                                       JIPipeRunRequest request, Instant createdAt, Instant startedAt,
                                       Instant finishedAt, JIPipeRunResult result, String failure,
                                       boolean cancelRequested) {
        return new JIPipeRunJob(id, schemaVersion, state, request, createdAt, startedAt, finishedAt,
                result, failure, cancelRequested);
    }

    public String getId() {
        return id;
    }

    public int getSchemaVersion() {
        return schemaVersion;
    }

    public JIPipeRunJobState getState() {
        return state;
    }

    public JIPipeRunRequest getRequest() {
        return request;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }

    public JIPipeRunResult getResult() {
        return result;
    }

    public String getFailure() {
        return failure;
    }

    /**
     * @return true while a running job has been asked to cancel but has not stopped yet
     */
    public boolean isCancelRequested() {
        return cancelRequested;
    }

    /**
     * Applies a state transition and its associated timestamps/outcome.
     * {@code QUEUED -> RUNNING} stamps {@code startedAt}; any terminal state stamps
     * {@code finishedAt}; a terminal state also clears the cancel flag.
     *
     * @throws IllegalStateException if the transition is not legal
     */
    public JIPipeRunJob withState(JIPipeRunJobState newState, Instant now) {
        if (!JIPipeRunJobState.isLegalTransition(state, newState)) {
            throw new IllegalStateException("Illegal run job transition " + state + " -> " + newState
                    + " for job '" + id + "'");
        }
        if (state == newState) {
            return this;
        }
        return new JIPipeRunJob(id, schemaVersion, newState, request, createdAt,
                newState == JIPipeRunJobState.RUNNING ? now : startedAt,
                newState.isTerminal() ? now : null,
                result,
                failure,
                newState.isTerminal() ? false : cancelRequested);
    }

    /**
     * Records the terminal outcome. The state must already be terminal; use
     * {@link #withState(JIPipeRunJobState, Instant)} first.
     */
    public JIPipeRunJob withResult(JIPipeRunResult newResult, String newFailure) {
        if (!state.isTerminal()) {
            throw new IllegalStateException("Cannot attach a result to non-terminal job state " + state);
        }
        return new JIPipeRunJob(id, schemaVersion, state, request, createdAt, startedAt, finishedAt,
                newResult, newFailure, false);
    }

    /**
     * Sets the "cancel requested" flag on a running or queued job. Canceling a terminal job is
     * the caller's error; the manager maps it to a conflict.
     */
    public JIPipeRunJob withCancelRequested(boolean requested) {
        if (state.isTerminal()) {
            throw new IllegalStateException("Cannot request cancellation of terminal job state " + state);
        }
        return new JIPipeRunJob(id, schemaVersion, state, request, createdAt, startedAt, finishedAt,
                result, failure, requested);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof JIPipeRunJob that)) {
            return false;
        }
        return Objects.equals(id, that.id)
                && schemaVersion == that.schemaVersion
                && state == that.state
                && cancelRequested == that.cancelRequested
                && Objects.equals(request, that.request)
                && Objects.equals(createdAt, that.createdAt)
                && Objects.equals(startedAt, that.startedAt)
                && Objects.equals(finishedAt, that.finishedAt)
                && Objects.equals(result, that.result)
                && Objects.equals(failure, that.failure);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, schemaVersion, state, request, createdAt, startedAt, finishedAt,
                result, failure, cancelRequested);
    }

    @Override
    public String toString() {
        return "JIPipeRunJob{" + id + ", " + state + ", " + request.getProject() + "}";
    }
}