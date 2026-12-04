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

package org.hkijena.jipipe.api.history;

import java.util.UUID;

/**
 * Schedules the delayed flushes of the parameter burst coalescer. The coalescer opens a
 * burst on a node's first parameter event and schedules the burst's flush; every further
 * event of the same burst reschedules it, so the flush runs once, after the burst went
 * quiet for the debounce duration. The scheduling is behind this interface so headless
 * tests flush deterministically (a manual implementation runs the pending flushes on
 * demand); the production implementation is the daemon executor
 * ({@link ExecutorJIPipeParameterBurstScheduler}).
 */
public interface JIPipeParameterBurstScheduler {

    /**
     * Schedules the flush of one node's burst. Implementations replace any pending flush of
     * the same node (the debounce: only the most recent schedule of a burst survives).
     *
     * @param nodeUuid the UUID of the node whose burst is flushed
     * @param flush    the flush runnable
     * @param delayMs  the delay in milliseconds
     */
    void schedule(UUID nodeUuid, Runnable flush, long delayMs);

    /**
     * Cancels the pending flush of one node (a no-op when nothing is pending).
     *
     * @param nodeUuid the UUID of the node
     */
    void cancel(UUID nodeUuid);
}
