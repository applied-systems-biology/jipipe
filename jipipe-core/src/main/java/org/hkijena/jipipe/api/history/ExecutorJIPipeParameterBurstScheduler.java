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

import javax.swing.SwingUtilities;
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
 * fired flush removes itself before it dispatches, so a burst flushed by other means (the
 * journal funnel points) is never flushed twice.
 * <p>
 * A fired flush is dispatched onto the EDT ({@link SwingUtilities#invokeLater}): the
 * coalescer's flush drives the journal ({@code recordDelta}, the pending-entry close, and
 * the {@code HistoryChangedEvent}), which the undo, redo, restore, and graph mutations drive
 * from the EDT, so the dispatch serializes every coalescer-driven journal step with those
 * mutations and the Swing dock receives its events on the event dispatch thread. The dispatch
 * works headless (the EDT exists in headless mode; the manual test schedulers do not
 * dispatch, so headless tests stay synchronous).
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
            // The flush runs on the EDT: the journal work serializes with the EDT-driven
            // undo/redo/graph mutations, and the Swing listeners receive their events on
            // the event dispatch thread (the scheduler lock is released above)
            SwingUtilities.invokeLater(flush);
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
