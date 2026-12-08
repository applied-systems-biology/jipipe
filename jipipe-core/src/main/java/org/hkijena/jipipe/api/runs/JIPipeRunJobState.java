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

/**
 * Terminal and non-terminal states of a {@link JIPipeRunJob}.
 * <p>
 * Legal transitions: {@code QUEUED -> RUNNING}, {@code QUEUED -> CANCELED},
 * {@code RUNNING -> SUCCEEDED}, {@code RUNNING -> FAILED}, {@code RUNNING -> CANCELED}.
 * Terminal states ({@link #isTerminal()}) never change.
 */
public enum JIPipeRunJobState {
    /**
     * Accepted, persisted, waiting for a worker.
     */
    QUEUED,
    /**
     * A worker is executing the run.
     */
    RUNNING,
    /**
     * Terminal: the run finished without exceptions.
     */
    SUCCEEDED,
    /**
     * Terminal: the run threw, was interrupted by a restart, or the JVM ran out of memory.
     */
    FAILED,
    /**
     * Terminal: the client canceled the job.
     */
    CANCELED;

    /**
     * @return true for {@link #SUCCEEDED}, {@link #FAILED}, and {@link #CANCELED}
     */
    public boolean isTerminal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELED;
    }

    /**
     * @param from source state
     * @param to   target state
     * @return true if {@code from -> to} is a legal transition. Staying in the same state
     * (including a terminal state reporting itself) is always legal, so event replays and
     * idempotent persistence never violate the contract.
     */
    public static boolean isLegalTransition(JIPipeRunJobState from, JIPipeRunJobState to) {
        if (from == to) {
            return true;
        }
        if (from.isTerminal()) {
            return false;
        }
        return switch (from) {
            case QUEUED -> to == RUNNING || to == CANCELED;
            case RUNNING -> to == SUCCEEDED || to == FAILED || to == CANCELED;
            default -> false;
        };
    }
}