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
import org.hkijena.jipipe.api.runs.JIPipeRunJobExecutor;
import org.hkijena.jipipe.api.runs.JIPipeRunJobManager;
import org.hkijena.jipipe.api.runs.JIPipeRunJobOutcome;
import org.hkijena.jipipe.api.runs.JIPipeRunOutputArtifact;
import org.hkijena.jipipe.api.runs.JIPipeRunProjectSource;
import org.hkijena.jipipe.api.runs.JIPipeRunRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration tests for the SSE progress endpoint over a real Jetty {@link RunServer}: event
 * framing, id/Last-Event-ID resume semantics, live streaming of a running job, and the
 * capability advertisement. Uses a fake executor (the pipeline itself is covered elsewhere);
 * the stream contract is what is under test here.
 */
class RunServerProgressStreamTests {

    private static final String TOKEN = "test-token";

    @TempDir
    Path storage;

    private JIPipeRunJobManager manager;
    private RunServer server;
    private HttpClient client;
    private String base;

    /**
     * Executor whose job blocks until released, and writes progress records into the job's
     * live temporary base the way JIPipeGraphRun would, then moves the store to logs/ on settle.
     */
    private static class FakeExecutor implements JIPipeRunJobExecutor {
        final CountDownLatch release = new CountDownLatch(1);
        final int records;

        FakeExecutor(int records) {
            this.records = records;
        }

        @Override
        public JIPipeRunJobOutcome execute(JIPipeRunJob job, Path jobDir) throws InterruptedException {
            try {
                Path live = jobDir.resolve("JIPipe.tmp.dir").resolve("abc").resolve("logs").resolve("run.ndjson");
                Files.createDirectories(live.getParent());
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < records; i++) {
                    sb.append("{\"n\":").append(i).append("}\n");
                }
                Files.writeString(live, sb.toString(), StandardCharsets.UTF_8);
                if (!release.await(30, TimeUnit.SECONDS)) {
                    throw new InterruptedException("not released");
                }
                Path settled = jobDir.resolve("logs").resolve("run.ndjson");
                Files.createDirectories(settled.getParent());
                Files.move(live, settled);
                return JIPipeRunJobOutcome.success("run");
            } catch (IOException e) {
                return JIPipeRunJobOutcome.failed(null, e.getMessage());
            }
        }

        @Override
        public List<JIPipeRunOutputArtifact> listArtifacts(JIPipeRunJob job, Path jobDir) {
            return List.of();
        }
    }

    @BeforeEach
    void startServer() throws Exception {
        manager = new JIPipeRunJobManager(storage, new FakeExecutor(5), 2);
        manager.initialize();
        server = new RunServer(new RunServerSettings(storage, "127.0.0.1", 0, 2, TOKEN, Duration.ZERO), manager);
        server.start();
        server.markReady();
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        base = "http://127.0.0.1:" + server.getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop();
        manager.close();
    }

    private HttpRequest request(String path) {
        return HttpRequest.newBuilder(URI.create(base + path))
                .header("Authorization", "Bearer " + TOKEN)
                .timeout(Duration.ofSeconds(30))
                .GET().build();
    }

    private String submitJob() throws Exception {
        Path project = storage.resolve("proj.jip");
        Files.writeString(project, "{}");
        JIPipeRunRequest request = JIPipeRunRequest.builder(JIPipeRunProjectSource.forPath(project)).build();
        return manager.submit(request, null).getId();
    }

    /**
     * Reads an SSE response into {@code sink} as frames complete; optionally stops after n
     * frames, otherwise until the server closes the stream. Returns nothing; the sink is the
     * result, so a caller can observe frames while the stream is still open.
     */
    private void readFrames(String path, String lastEventId, int limit, List<String> sink) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(base + path))
                .header("Authorization", "Bearer " + TOKEN)
                .header("Accept", "text/event-stream").GET();
        if (lastEventId != null) {
            builder.header("Last-Event-ID", lastEventId);
        }
        HttpResponse<java.io.InputStream> response = client.send(builder.build(),
                HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream"),
                "content type: " + response.headers().firstValue("Content-Type"));
        StringBuilder frame = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    if (frame.length() > 0) {
                        sink.add(frame.toString());
                        frame.setLength(0);
                        if (limit > 0 && sink.size() >= limit) {
                            break;
                        }
                    }
                } else {
                    if (frame.length() > 0) {
                        frame.append('\n');
                    }
                    frame.append(line);
                }
            }
        }
    }

    private List<String> readFrames(String path, String lastEventId, int limit) throws Exception {
        List<String> sink = new ArrayList<>();
        readFrames(path, lastEventId, limit, sink);
        return sink;
    }

    @Test
    void advertisesStreamingCapability() throws Exception {
        HttpResponse<String> response = client.send(request("/api/v1/server"), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("\"progress-streaming\""), response.body());
    }

    @Test
    void streamsSettledJobWithRecordIdsAndTerminalEvent() throws Exception {
        String id = submitJob();
        // Wait for the fake executor to write the store, then release and settle.
        awaitTrue(() -> Files.isDirectory(storage.resolve("jobs").resolve(id).resolve("JIPipe.tmp.dir")));
        ((FakeExecutor) managerExecutor()).release.countDown();
        awaitTrue(() -> manager.get(id).getState().isTerminal());

        List<String> frames = readFrames("/api/v1/runs/" + id + "/stream", null, 0);

        List<String> recordIds = frames.stream().filter(f -> f.contains("event: record"))
                .map(f -> f.lines().filter(l -> l.startsWith("id: ")).findFirst().orElse(""))
                .map(s -> s.substring("id: ".length())).toList();
        assertEquals(List.of("1", "2", "3", "4", "5"), recordIds);
        assertTrue(frames.stream().anyMatch(f -> f.contains("event: state") && f.contains("\"RUNNING\""))
                || frames.stream().anyMatch(f -> f.contains("event: state")), "state event present");
        String last = frames.get(frames.size() - 1);
        assertTrue(last.contains("event: end"), "terminal event last: " + last);
        assertTrue(last.contains("\"SUCCEEDED\""), last);
        assertTrue(last.contains("id: 5"), last);
    }

    @Test
    void resumesAfterDisconnectWithoutGapsOrDuplicates() throws Exception {
        String id = submitJob();
        awaitTrue(() -> Files.isDirectory(storage.resolve("jobs").resolve(id).resolve("JIPipe.tmp.dir")));
        // Read the first two frames of a still-running stream, then disconnect (limit).
        List<String> first = readFrames("/api/v1/runs/" + id + "/stream", null, 2);
        String lastId = first.get(first.size() - 1).lines().filter(l -> l.startsWith("id: "))
                .findFirst().orElseThrow().substring("id: ".length());

        ((FakeExecutor) managerExecutor()).release.countDown();
        awaitTrue(() -> manager.get(id).getState().isTerminal());

        List<String> resumed = readFrames("/api/v1/runs/" + id + "/stream", lastId, 0);
        List<String> recordIds = resumed.stream().filter(f -> f.contains("event: record"))
                .map(f -> f.lines().filter(l -> l.startsWith("id: ")).findFirst().orElse(""))
                .map(s -> s.substring("id: ".length())).toList();

        long expected = Long.parseLong(lastId) + 1;
        List<String> expectedIds = new ArrayList<>();
        for (long i = expected; i <= 5; i++) {
            expectedIds.add(String.valueOf(i));
        }
        assertEquals(expectedIds, recordIds, "no gaps, no duplicates after resume");
        assertTrue(resumed.get(resumed.size() - 1).contains("event: end"));
    }

    @Test
    void followsRunningJobLive() throws Exception {
        String id = submitJob();
        List<String> frames = new CopyOnWriteArrayList<>();
        AtomicBoolean ended = new AtomicBoolean();
        Thread reader = new Thread(() -> {
            try {
                readFrames("/api/v1/runs/" + id + "/stream", null, 0, frames);
                ended.set(true);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        reader.start();
        // The stream must deliver records while the job is still RUNNING.
        awaitTrue(() -> frames.stream().filter(f -> f.contains("event: record")).count() >= 5);
        assertFalse(manager.get(id).getState().isTerminal(), "records arrived before the job settled");

        ((FakeExecutor) managerExecutor()).release.countDown();
        reader.join(30_000);
        assertTrue(ended.get());
        assertEquals(5, frames.stream().filter(f -> f.contains("event: record")).count());
        assertTrue(frames.get(frames.size() - 1).contains("event: end"));
    }

    @Test
    void pollingServesRecordsWhileRunning() throws Exception {
        String id = submitJob();
        awaitTrue(() -> Files.isRegularFile(storage.resolve("jobs").resolve(id)
                .resolve("JIPipe.tmp.dir").resolve("abc").resolve("logs").resolve("run.ndjson")));

        HttpResponse<String> response = client.send(request("/api/v1/runs/" + id + "/progress?from=3"),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        var parsed = org.hkijena.jipipe.utils.json.JsonUtils.getObjectMapper().readTree(response.body());
        assertEquals("RUNNING", parsed.path("state").asText(), "job still running: " + response.body());
        assertTrue(parsed.path("available").asBoolean());
        assertEquals(2, parsed.path("records").size(), "from=3 skips the first three of five records");
        assertEquals(5, parsed.path("to").asLong());

        ((FakeExecutor) managerExecutor()).release.countDown();
    }

    @Test
    void unknownJobIs404() throws Exception {
        HttpResponse<String> response = client.send(request("/api/v1/runs/nope/stream"), HttpResponse.BodyHandlers.ofString());
        assertEquals(404, response.statusCode());
    }

    @Test
    void malformedResumeOffsetIs400() throws Exception {
        String id = submitJob();
        ((FakeExecutor) managerExecutor()).release.countDown();
        awaitTrue(() -> manager.get(id).getState().isTerminal());
        HttpResponse<String> response = client.send(request("/api/v1/runs/" + id + "/stream?from=nope"),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(400, response.statusCode());
        assertTrue(response.body().contains("BAD_REQUEST"), response.body());
    }

    @Test
    void streamRequiresToken() throws Exception {
        String id = submitJob();
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/runs/" + id + "/stream")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, response.statusCode());
    }

    private JIPipeRunJobExecutor managerExecutor() throws Exception {
        var field = JIPipeRunJobManager.class.getDeclaredField("executor");
        field.setAccessible(true);
        return (JIPipeRunJobExecutor) field.get(manager);
    }

    @FunctionalInterface
    private interface Condition {
        boolean test() throws Exception;
    }

    private static void awaitTrue(Condition condition) throws Exception {
        long deadline = System.currentTimeMillis() + 30_000;
        while (!condition.test()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("condition not met within 30 s");
            }
            Thread.sleep(10);
        }
    }
}