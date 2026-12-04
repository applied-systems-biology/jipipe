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

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * The production {@link JIPipeParameterBurstScheduler}: a single daemon
 * {@link ScheduledExecutorService} thread shared by all bursts of one coalescer. The thread
 * is created lazily on the first schedule, so a project without parameter bursts never
 * starts one. A schedule replaces any pending flush of the same node (the debounce), and a
 * fired flush removes itself before it runs, so a burst flushed by other means (the journal
 * funnel points) is never flushed twice.
 */
public class ExecutorJIPipeParameterBurstScheduler implements JIPipeParameterBurstScheduler {

    private final Map<UUID, ScheduledFuture<?>> pending = new HashMap<>();
    private ScheduledExecutorService executor;

    @Override
    public synchronized void schedule(UUID nodeUuid, Runnable flush, long delayMs) {
        cancel(nodeUuid);
        if (executor == null) {
            executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "JIPipe parameter burst scheduler");
                thread.setDaemon(true);
                return thread;
            });
        }
        pending.put(nodeUuid, executor.schedule(() -> {
            synchronized (this) {
                pending.remove(nodeUuid);
            }
            flush.run();
        }, delayMs, TimeUnit.MILLISECONDS));
    }

    @Override
    public synchronized void cancel(UUID nodeUuid) {
        ScheduledFuture<?> future = pending.remove(nodeUuid);
        if (future != null) {
            future.cancel(false);
        }
    }
}
