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

import com.fasterxml.jackson.databind.JsonNode;
import org.hkijena.jipipe.api.runs.JIPipeRunJob;
import org.hkijena.jipipe.api.runs.JIPipeRunJobExecutor;
import org.hkijena.jipipe.api.runs.JIPipeRunJobManager;
import org.hkijena.jipipe.api.runs.JIPipeRunJobOutcome;
import org.hkijena.jipipe.api.runs.JIPipeRunJobState;
import org.hkijena.jipipe.api.runs.JIPipeRunOutputArtifact;
import org.hkijena.jipipe.api.runs.JIPipeRunProjectSource;
import org.hkijena.jipipe.api.runs.JIPipeRunRequest;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration tests for the server lifecycle over a real Jetty {@link RunServer} (#1448):
 * the stopping state (new submits get 503 while the listener is still up), the gated
 * {@code POST /api/v1/shutdown} endpoint, and the retention sweep on start.
 */
class RunServerLifecycleTests {

    private static final String TOKEN = "test-token";

    @TempDir
    Path storage;

    private JIPipeRunJobManager manager;
    private RunServer server;
    private HttpClient client;
    private String base;

    /**
     * Executor whose job blocks until released.
     */
    private static class BlockingExecutor implements JIPipeRunJobExecutor {
        final CountDownLatch release = new CountDownLatch(1);

        @Override
        public JIPipeRunJobOutcome execute(JIPipeRunJob job, Path jobDir) throws InterruptedException {
            release.await(30, TimeUnit.SECONDS);
            return JIPipeRunJobOutcome.success("u");
        }

        @Override
        public List<JIPipeRunOutputArtifact> listArtifacts(JIPipeRunJob job, Path jobDir) {
            return List.of();
        }
    }

    /**
     * Executor that finishes immediately.
     */
    private static class InstantExecutor implements JIPipeRunJobExecutor {
        @Override
        public JIPipeRunJobOutcome execute(JIPipeRunJob job, Path jobDir) {
            return JIPipeRunJobOutcome.success("u");
        }

        @Override
        public List<JIPipeRunOutputArtifact> listArtifacts(JIPipeRunJob job, Path jobDir) {
            return List.of();
        }
    }

    private void startServer(JIPipeRunJobExecutor executor) throws Exception {
        manager = new JIPipeRunJobManager(storage, executor, 2);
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

    private HttpResponse<String> send(String method, String path, byte[] body) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Authorization", "Bearer " + TOKEN)
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body))
                .timeout(Duration.ofSeconds(30))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void awaitState(String jobId, JIPipeRunJobState state) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 30_000;
        while (manager.get(jobId).getState() != state) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("job never reached " + state);
            }
            Thread.sleep(10);
        }
    }

    /**
     * Backdates a record file's created-at (and finished-at) fields by the given hours.
     */
    private static void backdateRecord(Path recordFile, double hours) throws IOException {
        JsonNode node = JsonUtils.getObjectMapper().readTree(recordFile.toFile());
        var object = (com.fasterxml.jackson.databind.node.ObjectNode) node;
        String then = java.time.Instant.now().minusSeconds((long) (hours * 3600)).toString();
        if (object.hasNonNull("created-at")) {
            object.put("created-at", then);
        }
        if (object.hasNonNull("finished-at")) {
            object.put("finished-at", then);
        }
        Files.writeString(recordFile, JsonUtils.getObjectMapper().writeValueAsString(object));
    }

    // ===== tests =====

    @Test
    void serverInfoReportsLifecycleStates() throws Exception {
        startServer(new InstantExecutor());
        HttpResponse<String> ready = send("GET", "/api/v1/server", null);
        assertEquals("ready", JsonUtils.getObjectMapper().readTree(ready.body()).path("state").asText());
    }

    @Test
    void submitDuringStoppingIs503WhileTheListenerIsUp() throws Exception {
        BlockingExecutor executor = new BlockingExecutor();
        manager = new JIPipeRunJobManager(storage, executor, 2);
        manager.initialize();
        // A long drain keeps the listener answering while it waits for the running job.
        server = new RunServer(new RunServerSettings(storage, "127.0.0.1", 0, 2, TOKEN, Duration.ofSeconds(30)), manager);
        server.start();
        server.markReady();
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        base = "http://127.0.0.1:" + server.getPort();

        Path project = storage.resolve("proj.jip");
        Files.writeString(project, "{}");
        String jobId = manager.submit(JIPipeRunRequest.builder(JIPipeRunProjectSource.forPath(project)).build(), null).getId();
        awaitState(jobId, JIPipeRunJobState.RUNNING);

        Thread stopper = new Thread(server::stop);
        stopper.start();
        try {
            long deadline = System.currentTimeMillis() + 10_000;
            String state = "";
            while (!"stopping".equals(state)) {
                assertTrue(System.currentTimeMillis() < deadline, "server never reported stopping");
                HttpResponse<String> info = send("GET", "/api/v1/server", null);
                state = JsonUtils.getObjectMapper().readTree(info.body()).path("state").asText();
                Thread.sleep(20);
            }

            HttpResponse<String> rejected = send("POST", "/api/v1/runs",
                    ("{\"project\":{\"path\":\"" + project + "\"}}").getBytes(StandardCharsets.UTF_8));
            assertEquals(503, rejected.statusCode(), rejected.body());
        } finally {
            executor.release.countDown();
            stopper.join(30_000);
        }

        assertEquals(JIPipeRunJobState.SUCCEEDED, manager.get(jobId).getState(),
                "the drain window let the running job finish");
    }

    @Test
    void shutdownEndpointIsDisabledByDefault() throws Exception {
        startServer(new InstantExecutor());
        HttpResponse<String> response = send("POST", "/api/v1/shutdown", null);
        assertEquals(404, response.statusCode(), "the operator endpoint is off by default");
    }

    @Test
    void shutdownEndpointStopsTheServerGracefully() throws Exception {
        manager = new JIPipeRunJobManager(storage, new InstantExecutor(), 2);
        manager.initialize();
        server = new RunServer(new RunServerSettings(storage, "127.0.0.1", 0, 2, TOKEN,
                Duration.ZERO, RunServerSettings.DEFAULT_MAX_UPLOAD_BYTES,
                Duration.ofHours(24), Duration.ofMinutes(15), true), manager);
        server.start();
        server.markReady();
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        base = "http://127.0.0.1:" + server.getPort();

        HttpResponse<String> response = send("POST", "/api/v1/shutdown", null);
        assertEquals(202, response.statusCode(), response.body());

        // The listener goes down (async, after the response)
        long deadline = System.currentTimeMillis() + 15_000;
        IOException last = null;
        while (System.currentTimeMillis() < deadline) {
            try {
                send("GET", "/api/v1/server", null);
                Thread.sleep(50);
            } catch (IOException e) {
                last = e;
                break;
            }
        }
        assertTrue(last != null, "the server must stop after /api/v1/shutdown");
    }

    @Test
    void startSweepsExpiredRecordsButKeepsFreshOnes() throws Exception {
        // Terminal job + completed session, backdated beyond the retention window.
        JIPipeRunJobManager old = new JIPipeRunJobManager(storage, new InstantExecutor(), 1);
        old.initialize();
        Path project = storage.resolve("proj.jip");
        Files.writeString(project, "{}");
        JIPipeRunJob finished = old.submit(JIPipeRunRequest.builder(JIPipeRunProjectSource.forPath(project)).build(), null);
        long deadline = System.currentTimeMillis() + 10_000;
        while (!old.get(finished.getId()).getState().isTerminal()) {
            assertTrue(System.currentTimeMillis() < deadline);
            Thread.sleep(10);
        }
        var uploads = old.getUploadStore();
        var fresh = uploads.create();
        uploads.addFile(fresh.getId(), "project.jip", new java.io.ByteArrayInputStream(new byte[] {'{', '}'}));
        uploads.complete(fresh.getId());
        var expired = uploads.create();
        old.close();

        backdateRecord(storage.resolve("jobs").resolve(finished.getId()).resolve("job.json"), 48);
        backdateRecord(storage.resolve("uploads").resolve(expired.getId()).resolve("session.json"), 48);

        manager = new JIPipeRunJobManager(storage, new InstantExecutor(), 1);
        manager.initialize();
        server = new RunServer(new RunServerSettings(storage, "127.0.0.1", 0, 1, TOKEN,
                Duration.ZERO, RunServerSettings.DEFAULT_MAX_UPLOAD_BYTES,
                Duration.ofHours(24), Duration.ofMinutes(15), false), manager);
        server.start();
        server.markReady();
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        base = "http://127.0.0.1:" + server.getPort();

        assertTrue(manager.find(finished.getId()).isEmpty(), "the expired job was swept on start");
        assertFalse(Files.exists(storage.resolve("jobs").resolve(finished.getId())));
        assertTrue(uploads.find(expired.getId()).isEmpty(), "the expired session was swept on start");
        assertTrue(uploads.find(fresh.getId()).isPresent(), "the fresh session survives");
    }
}
