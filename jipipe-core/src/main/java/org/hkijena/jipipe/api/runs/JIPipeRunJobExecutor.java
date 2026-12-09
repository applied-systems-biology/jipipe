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

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * Executes one accepted job against its materialized project copy.
 * <p>
 * Separated from {@link JIPipeRunJobManager} so the manager's queueing, state machine,
 * persistence, and cancellation logic can be tested without running a pipeline, and so a
 * future in-process GUI can provide its own executor.
 */
public interface JIPipeRunJobExecutor {

    /**
     * Runs a job to completion. Implementations must honor interruption (a canceled job
     * throws {@link InterruptedException} or returns a failed outcome promptly) and must not
     * throw for expected failures: they go into the result instead.
     *
     * @param job       the job in state {@link JIPipeRunJobState#RUNNING}
     * @param jobDir    the job directory (contains {@code project.jip}, {@code input/}, {@code output/}, {@code logs/})
     * @return the terminal outcome
     * @throws InterruptedException when the job was canceled
     */
    JIPipeRunJobOutcome execute(JIPipeRunJob job, Path jobDir) throws InterruptedException;

    /**
     * Lists the output artifacts of a finished job (used when serializing the terminal result).
     *
     * @param job    the job
     * @param jobDir the job directory
     * @return the artifacts, never null
     */
    List<JIPipeRunOutputArtifact> listArtifacts(JIPipeRunJob job, Path jobDir) throws IOException;

    /**
     * Cancels a running job. Called when a job is canceled while executing, and on a
     * shutdown that stops waiting for it. Implementations must trigger their run's
     * cooperative cancellation path (for a pipeline run: the run's progress-info
     * cancellation, which also terminates child process trees through the existing
     * process supervision) and must still honor interruption in {@link #execute}.
     * The default does nothing, so test executors only implement what they need.
     *
     * @param job the running job
     */
    default void cancel(JIPipeRunJob job) {
    }
}