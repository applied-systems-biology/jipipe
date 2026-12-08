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

package org.hkijena.jipipe.servers.run;

import org.hkijena.jipipe.api.runs.JIPipeRunJob;
import org.hkijena.jipipe.api.runs.JIPipeRunJobState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Tails the NDJSON progress store of one run job and pushes every record to a listener until
 * the job reaches a terminal state and the store is drained. This is the transport-agnostic
 * core of the SSE stream endpoint ({@code GET /api/v1/runs/<id>/stream}); the servlet only
 * maps listener calls onto {@code text/event-stream} frames.
 * <p>
 * Store resolution: the settled location ({@code <jobDir>/logs/<runUuid>.ndjson}) is tried
 * first, then any store in the settled directory, then the live location under the project's
 * temporary base. The last two work by pattern because there is exactly one run per job
 * directory and the run UUID is only attached to the job record when it settles - this is
 * what makes live streaming during {@code RUNNING} possible (spec 8.3, acceptance of
 * #1447). Byte offsets survive the live-to-settled move (a rename preserves content), so
 * following a job across the move loses nothing and repeats nothing.
 * <p>
 * Id semantics: {@code id} equals the {@code from} value a reconnecting client resumes with,
 * i.e. one past the zero-based line index of the last emitted record - identical to the
 * {@code to} of the polling endpoint, so SSE reconnect ({@code Last-Event-ID}) and polling
 * resume ({@code from}) are the same number. {@link Listener#state} and {@link Listener#end}
 * carry the same number.
 * <p>
 * Threading: {@link #stream(Listener)} blocks the calling thread; one stream per connection.
 * It returns when the job is terminal and drained, when {@code cancelled} turns true, or
 * when the listener throws (client disconnect); a listener {@link IOException} propagates.
 */
public final class RunProgressStreamer {

    private static final Logger LOGGER = LoggerFactory.getLogger(RunProgressStreamer.class);

    /**
     * Sink of one streaming session; the transport maps these calls onto its wire format.
     */
    public interface Listener {

        /**
         * One progress record.
         *
         * @param id       the from value a reconnecting client resumes with
         * @param jsonLine the raw NDJSON line (already JSON; passed through unmodified)
         */
        void record(long id, String jsonLine) throws IOException;

        /**
         * The job state (sent on the first cycle and on every change).
         */
        void state(long id, JIPipeRunJob job) throws IOException;

        /**
         * The stream is complete: the job is terminal and all records were emitted.
         */
        void end(long id, JIPipeRunJob job) throws IOException;

        /**
         * A cycle passed without emitting anything (heartbeat hook).
         */
        default void idle(long id) throws IOException {
        }
    }

    private final Supplier<JIPipeRunJob> jobSupplier;
    private final Path jobDirectory;
    private final long fromLine;
    private final long pollMillis;
    private final BooleanSupplier cancelled;
    /**
     * @param jobSupplier  re-read every cycle so state changes and the settled result appear
     * @param jobDirectory the streamed job's directory ({@code logs/}, {@code JIPipe.tmp.dir/})
     * @param fromLine     the first record to emit (0 = from the beginning)
     * @param pollInterval how often the store is polled for new records
     * @param cancelled    polled every cycle; turning true ends the stream without an end event
     */
    public RunProgressStreamer(Supplier<JIPipeRunJob> jobSupplier, Path jobDirectory, long fromLine,
                               Duration pollInterval, BooleanSupplier cancelled) {
        this.jobSupplier = jobSupplier;
        this.jobDirectory = jobDirectory;
        this.fromLine = fromLine;
        this.pollMillis = pollInterval.toMillis();
        this.cancelled = cancelled;
    }

    /**
     * Runs the stream to completion (blocking).
     */
    public void stream(Listener listener) throws IOException {
        TailState state = new TailState();
        JIPipeRunJobState lastState = null;
        while (!cancelled.getAsBoolean()) {
            JIPipeRunJob job = jobSupplier.get();
            if (job == null) {
                // The job record vanished (deleted by another client); nothing left to stream.
                return;
            }
            if (job.getState() != lastState) {
                listener.state(eventId(state), job);
                lastState = job.getState();
            }
            boolean emitted = false;
            Path file = resolveProgressStore(jobDirectory, runUuidOf(job));
            if (file != null) {
                long before = state.linesSeen;
                emitNewLines(file, state, listener);
                emitted = state.linesSeen != before;
            }
            if (job.getState().isTerminal()) {
                listener.end(eventId(state), job);
                return;
            }
            if (!emitted) {
                listener.idle(eventId(state));
            }
            try {
                Thread.sleep(pollMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * The id carried by state and end events: the resume position, which is {@code fromLine}
     * until the stream has consumed past it.
     */
    private long eventId(TailState state) {
        return Math.max(fromLine, state.linesSeen);
    }

    /**
     * Locates the NDJSON progress store of the job, or null while none exists yet.
     * Package-visible: the polling endpoint uses the same resolution.
     */
    static Path resolveProgressStore(Path jobDirectory, String runUuid) {
        Path logsDir = jobDirectory.resolve("logs");
        if (runUuid != null) {
            Path settled = logsDir.resolve(runUuid + ".ndjson");
            if (Files.isRegularFile(settled)) {
                return settled;
            }
        }
        // One run per job directory: any store in the settled directory is the run's store.
        Path settledAny = firstNdjsonIn(logsDir);
        if (settledAny != null) {
            return settledAny;
        }
        // Live location: <jobDirectory>/JIPipe.tmp.dir/<random>/logs/<runUuid>.ndjson, where
        // both the random subdirectory and the run UUID are unknown to readers while running.
        Path tmpRoot = jobDirectory.resolve("JIPipe.tmp.dir");
        if (Files.isDirectory(tmpRoot)) {
            try (var dirs = Files.newDirectoryStream(tmpRoot)) {
                for (Path dir : dirs) {
                    Path live = firstNdjsonIn(dir.resolve("logs"));
                    if (live != null) {
                        return live;
                    }
                }
            } catch (IOException ignored) {
                // The temporary directory is concurrently created/cleaned; retry next cycle.
            }
        }
        return null;
    }

    private static String runUuidOf(JIPipeRunJob job) {
        return job.getResult() == null ? null : job.getResult().getRunUuid();
    }

    private static Path firstNdjsonIn(Path directory) {
        if (!Files.isDirectory(directory)) {
            return null;
        }
        try (var stream = Files.newDirectoryStream(directory, "*.ndjson")) {
            Path best = null;
            for (Path candidate : stream) {
                String name = candidate.getFileName().toString();
                if (best == null || name.compareTo(best.getFileName().toString()) < 0) {
                    best = candidate;
                }
            }
            return best;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Emits all complete lines after {@code state.byteOffset}. Only complete lines are
     * consumed (a torn final line from a crash is picked up once completed); the offset is
     * committed after the listener accepted the record, so a throwing listener (client
     * disconnect) never loses a record.
     */
    private void emitNewLines(Path file, TailState state, Listener listener) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            long size = channel.size();
            if (size < state.byteOffset) {
                // Should not happen (append-only store, move preserves content); skip the
                // truncated content and keep numbering consistent.
                LOGGER.warn("Progress store {} shrank from {} to {} bytes; skipping the difference",
                        file, state.byteOffset, size);
                state.byteOffset = size;
                return;
            }
            channel.position(state.byteOffset);
            InputStream in = Channels.newInputStream(channel);
            ByteArrayOutputStream lineBuffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            long position = state.byteOffset;
            int read;
            while ((read = in.read(chunk)) > 0) {
                for (int i = 0; i < read; i++) {
                    position++;
                    if (chunk[i] == '\n') {
                        String line = lineBuffer.toString(StandardCharsets.UTF_8);
                        lineBuffer.reset();
                        if (line.endsWith("\r")) {
                            line = line.substring(0, line.length() - 1);
                        }
                        if (!line.isBlank()) {
                            // linesSeen counts lines of this file; the id is the from value that
                            // skips the record on reconnect. With fromLine = 1 (the client saw
                            // record id 1), record id 1 is skipped and reading starts at id 2.
                            state.linesSeen++;
                            if (state.linesSeen > fromLine) {
                                listener.record(state.linesSeen, line);
                            }
                        }
                        state.byteOffset = position;
                    } else {
                        lineBuffer.write(chunk[i]);
                    }
                }
            }
        }
    }

    /**
     * Mutable position of one stream: the byte offset in the current store file and the next
     * record id (identical numbering across the live-to-settled move).
     */
    private static final class TailState {
        long byteOffset;
        long linesSeen;
    }
}
