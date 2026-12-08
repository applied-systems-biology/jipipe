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
import org.hkijena.jipipe.api.runs.JIPipeRunProjectSource;
import org.hkijena.jipipe.api.runs.JIPipeRunRequest;
import org.hkijena.jipipe.api.runs.JIPipeRunResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Contract tests for the SSE progress streamer core: id semantics (the id equals the from
 * value a reconnecting client resumes with), live-to-settled store resolution, resume by
 * offset, disconnect behavior, and terminal draining.
 */
class RunProgressStreamerTests {

    @TempDir
    Path jobDir;

    private static final Duration POLL = Duration.ofMillis(5);

    // ===== helpers =====

    private static JIPipeRunRequest request() {
        return JIPipeRunRequest.builder(JIPipeRunProjectSource.forPath(Path.of("x.jip"))).build();
    }

    /**
     * Builds a job in the requested state; {@code runUuid} is only legal for terminal states
     * (the manager attaches the result at settle).
     */
    private static JIPipeRunJob job(JIPipeRunJobState state, String runUuid) {
        JIPipeRunJob job = JIPipeRunJob.create(request());
        if (state != JIPipeRunJobState.QUEUED) {
            job = job.withState(JIPipeRunJobState.RUNNING, Instant.now());
            if (state != JIPipeRunJobState.RUNNING) {
                job = job.withState(state, Instant.now());
            }
        }
        if (runUuid != null) {
            assertTrue(state.isTerminal(), "runUuid requires a terminal state");
            job = job.withResult(new JIPipeRunResult(runUuid, List.of(), null), null);
        }
        return job;
    }

    private static Path writeLines(Path file, List<String> lines) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, lines, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        return file;
    }

    private static void await(long timeoutMs, Supplier<Boolean> condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!Boolean.TRUE.equals(condition.get())) {
            if (System.currentTimeMillis() > deadline) {
                fail("condition not met within " + timeoutMs + " ms");
            }
            Thread.sleep(5);
        }
    }

    private static class RecordingListener implements RunProgressStreamer.Listener {
        final List<String> events = new CopyOnWriteArrayList<>();
        final List<String> records = new CopyOnWriteArrayList<>();
        final AtomicInteger idleCount = new AtomicInteger();
        volatile IOException failNextRecordWith = null;
        volatile boolean ended = false;

        @Override
        public void record(long id, String jsonLine) throws IOException {
            events.add("record:" + id);
            records.add(jsonLine);
            IOException failure = failNextRecordWith;
            if (failure != null) {
                throw failure;
            }
        }

        @Override
        public void state(long id, JIPipeRunJob job) {
            events.add("state:" + job.getState() + ":" + id);
        }

        @Override
        public void end(long id, JIPipeRunJob job) {
            ended = true;
            events.add("end:" + job.getState() + ":" + id);
        }

        @Override
        public void idle(long id) throws IOException {
            idleCount.incrementAndGet();
        }
    }

    private static List<String> recordIds(RecordingListener listener) {
        return listener.events.stream().filter(e -> e.startsWith("record:"))
                .map(e -> e.substring("record:".length())).toList();
    }

    // ===== tests =====

    @Test
    void emitsExistingRecordsThenStateAndTerminalEvent() throws Exception {
        writeLines(jobDir.resolve("logs").resolve("run.ndjson"),
                List.of("{\"k\":1}", "{\"k\":2}", "{\"k\":3}"));
        AtomicReference<JIPipeRunJob> job = new AtomicReference<>(job(JIPipeRunJobState.SUCCEEDED, "run"));
        RecordingListener listener = new RecordingListener();

        new RunProgressStreamer(job::get, jobDir, 0, POLL, () -> false).stream(listener);

        assertTrue(listener.ended);
        assertEquals(List.of("{\"k\":1}", "{\"k\":2}", "{\"k\":3}"), listener.records);
        // id = the from value a reconnecting client resumes with (one past the emitted line)
        assertEquals(List.of("1", "2", "3"), recordIds(listener));
        assertEquals("end:SUCCEEDED:3", listener.events.get(listener.events.size() - 1));
        assertTrue(listener.events.contains("state:SUCCEEDED:0"), "initial state event: " + listener.events);
    }

    @Test
    void resumesFromLineOffsetWithoutReplaying() throws Exception {
        writeLines(jobDir.resolve("logs").resolve("run.ndjson"),
                List.of("{\"k\":1}", "{\"k\":2}", "{\"k\":3}"));
        AtomicReference<JIPipeRunJob> job = new AtomicReference<>(job(JIPipeRunJobState.SUCCEEDED, "run"));

        // A client that saw record 1 (id 1) reconnects with Last-Event-ID: 1 = from 1.
        RecordingListener listener = new RecordingListener();
        new RunProgressStreamer(job::get, jobDir, 1, POLL, () -> false).stream(listener);
        assertEquals(List.of("{\"k\":2}", "{\"k\":3}"), listener.records);
        assertEquals(List.of("2", "3"), recordIds(listener));
        assertEquals("end:SUCCEEDED:3", listener.events.get(listener.events.size() - 1));

        // Resuming from the end id yields nothing and still terminates.
        RecordingListener tail = new RecordingListener();
        new RunProgressStreamer(job::get, jobDir, 3, POLL, () -> false).stream(tail);
        assertTrue(tail.records.isEmpty());
        assertEquals("end:SUCCEEDED:3", tail.events.get(tail.events.size() - 1));
    }

    @Test
    void followsLiveToSettledMoveWithoutGapsOrDuplicates() throws Exception {
        // While running: store in the project's temporary base; the executor moves it to
        // <jobDir>/logs/ when the job settles. The stream must survive the move.
        Path live = writeLines(jobDir.resolve("JIPipe.tmp.dir").resolve("abc").resolve("logs").resolve("run.ndjson"),
                List.of("{\"k\":1}", "{\"k\":2}"));
        AtomicReference<JIPipeRunJob> job = new AtomicReference<>(job(JIPipeRunJobState.RUNNING, null));
        RecordingListener listener = new RecordingListener();
        Thread thread = new Thread(() -> {
            try {
                new RunProgressStreamer(job::get, jobDir, 0, POLL, () -> false).stream(listener);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        thread.start();

        await(10_000, () -> listener.records.size() >= 2);
        Path settled = jobDir.resolve("logs").resolve("run.ndjson");
        Files.createDirectories(settled.getParent());
        Files.move(live, settled);
        writeLines(settled, List.of("{\"k\":3}", "{\"k\":4}"));
        await(10_000, () -> listener.records.size() >= 4);

        job.set(job(JIPipeRunJobState.SUCCEEDED, "run"));
        await(10_000, () -> listener.ended);

        assertEquals(List.of("{\"k\":1}", "{\"k\":2}", "{\"k\":3}", "{\"k\":4}"), listener.records);
        assertEquals(List.of("1", "2", "3", "4"), recordIds(listener));
    }

    @Test
    void picksUpStoreThatAppearsWhileStreaming() throws Exception {
        AtomicReference<JIPipeRunJob> job = new AtomicReference<>(job(JIPipeRunJobState.RUNNING, null));
        RecordingListener listener = new RecordingListener();
        Thread thread = new Thread(() -> {
            try {
                new RunProgressStreamer(job::get, jobDir, 0, POLL, () -> false).stream(listener);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        thread.start();

        await(10_000, () -> listener.events.stream().anyMatch(e -> e.startsWith("state:RUNNING")));
        writeLines(jobDir.resolve("JIPipe.tmp.dir").resolve("abc").resolve("logs").resolve("run.ndjson"),
                List.of("{\"k\":1}", "{\"k\":2}"));
        await(10_000, () -> listener.records.size() >= 2);

        job.set(job(JIPipeRunJobState.SUCCEEDED, "run"));
        await(10_000, () -> listener.ended);

        assertEquals(List.of("{\"k\":1}", "{\"k\":2}"), listener.records);
    }

    @Test
    void endsImmediatelyWhenTerminalJobHasNoStore() throws IOException {
        AtomicReference<JIPipeRunJob> job = new AtomicReference<>(job(JIPipeRunJobState.CANCELED, null));
        RecordingListener listener = new RecordingListener();

        new RunProgressStreamer(job::get, jobDir, 0, POLL, () -> false).stream(listener);

        assertTrue(listener.ended);
        assertTrue(listener.records.isEmpty());
        assertTrue(listener.events.contains("state:CANCELED:0"));
        assertEquals("end:CANCELED:0", listener.events.get(listener.events.size() - 1));
    }

    @Test
    void stopsWhenCancelled() throws Exception {
        AtomicReference<JIPipeRunJob> job = new AtomicReference<>(job(JIPipeRunJobState.RUNNING, null));
        AtomicBoolean cancelled = new AtomicBoolean();
        RecordingListener listener = new RecordingListener() {
            @Override
            public void idle(long id) throws IOException {
                super.idle(id);
                if (idleCount.get() >= 3) {
                    cancelled.set(true);
                }
            }
        };

        Thread thread = new Thread(() -> {
            try {
                new RunProgressStreamer(job::get, jobDir, 0, POLL, cancelled::get).stream(listener);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        thread.start();
        thread.join(10_000);

        assertTrue(!thread.isAlive(), "stream() must return after cancellation");
        assertTrue(listener.idleCount.get() >= 3);
        assertTrue(listener.events.stream().noneMatch(e -> e.startsWith("end:")), "no end without terminal job");
    }

    @Test
    void clientDisconnectPropagatesAndStopsTheLoop() throws Exception {
        writeLines(jobDir.resolve("logs").resolve("run.ndjson"), List.of("{\"k\":1}", "{\"k\":2}"));
        AtomicReference<JIPipeRunJob> job = new AtomicReference<>(job(JIPipeRunJobState.RUNNING, null));
        RecordingListener listener = new RecordingListener();
        listener.failNextRecordWith = new IOException("client gone");

        assertThrows(IOException.class,
                () -> new RunProgressStreamer(job::get, jobDir, 0, POLL, () -> false).stream(listener));

        assertEquals(List.of("state:RUNNING:0", "record:1"), listener.events,
                "state event, then exactly one record, no end event");
    }
}
