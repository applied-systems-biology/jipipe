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

package org.hkijena.jipipe.api.run;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.progress.JIPipeProgressLog;
import org.hkijena.jipipe.api.progress.JIPipeProgressRecord;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The transcript-8 field report: a fast MCP run left the log panel with
 * eternal spinners - rows created by {@code resolveAndLog} ("Remove outdated
 * cache", "Iteration 1") are only finished by the store's finish sweep, and
 * the sweep ran AFTER the worker unsubscribed its batch forwarding, so the
 * queue panels never received the terminal node states. The worker must
 * forward the final batch (with the sweep's records) before it unsubscribes.
 */
class JIPipeRunnableWorkerTest {

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    /**
     * A run that opens one {@code resolveAndLog} child node and ends without
     * finishing it (the legacy resolve scope): the store's finish sweep is
     * the only writer of that node's terminal state.
     */
    private static class SweepRun implements JIPipeRunnable {
        private JIPipeProgressInfo progressInfo = new JIPipeProgressInfo();
        private final UUID uuid = UUID.randomUUID();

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
            return "sweep test run";
        }

        @Override
        public void run() {
            JIPipeProgressInfo child = progressInfo.resolveAndLog("Remove outdated cache");
            child.log("done quickly");
            // No explicit finish: the resolve scope's node stays RUNNING
            // until the store's finish sweep closes it
        }
    }

    @Test
    void theFinalBatchCarriesTheSweptNodeStates() throws Exception {
        SweepRun run = new SweepRun();
        JIPipeRunnableWorker worker = new JIPipeRunnableWorker(run, false);

        List<JIPipeRunnable.ProgressEvent> events = new ArrayList<>();
        CountDownLatch firstBatch = new CountDownLatch(1);
        worker.getProgressEventEmitter().subscribe(event -> {
            events.add(event);
            firstBatch.countDown();
        });

        worker.execute();
        worker.get();
        // The final batch is forwarded from done()'s finally (on the EDT, via
        // the store's writer thread): waiting on the first forwarded batch is
        // the only reliable signal - worker.get() and the EDT posting of
        // done() race, so an invokeAndWait flush can run before done() does.
        assertTrue(firstBatch.await(10, TimeUnit.SECONDS),
                "the worker must forward progress batches (none arrived)");

        // Find the resolve-created node and assert its terminal state was
        // forwarded (the queue panels render from these batches)
        Integer sweepNodeId = null;
        boolean sawNodeFinished = false;
        for (JIPipeRunnable.ProgressEvent event : events) {
            JIPipeProgressLog.ProgressBatchEvent batch = event.getBatch();
            for (JIPipeProgressRecord record : ((JIPipeProgressLog) batch.getSource())
                    .readRecords(batch.fromLine(), batch.toLine() - batch.fromLine() + 1)) {
                if (record instanceof JIPipeProgressRecord.Node node
                        && "Remove outdated cache".equals(node.l())) {
                    sweepNodeId = node.id();
                }
                if (record instanceof JIPipeProgressRecord.NodeFinished finished
                        && sweepNodeId != null && finished.id() == sweepNodeId) {
                    sawNodeFinished = true;
                }
            }
        }
        assertNotNull(sweepNodeId, "the resolve-created node must have been begun");
        assertTrue(sawNodeFinished,
                "the worker must forward the finish sweep's terminal state for resolve-created nodes "
                        + "(the eternal-spinner fix)");
    }
}
