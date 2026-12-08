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
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration tests for the upload session endpoints over a real Jetty {@link RunServer}:
 * session lifecycle, size and name limits, submit-time validation of referenced sessions,
 * and the end-to-end flow (upload project and inputs, submit, materialize, run).
 */
class RunServerUploadTests {

    private static final String TOKEN = "test-token";

    @TempDir
    Path storage;

    private JIPipeRunJobManager manager;
    private RunServer server;
    private HttpClient client;
    private String base;

    /**
     * Executor that succeeds without executing a pipeline (the upload contract is under test).
     */
    private static class FakeExecutor implements JIPipeRunJobExecutor {
        @Override
        public JIPipeRunJobOutcome execute(JIPipeRunJob job, Path jobDir) {
            return JIPipeRunJobOutcome.success("u");
        }

        @Override
        public List<JIPipeRunOutputArtifact> listArtifacts(JIPipeRunJob job, Path jobDir) {
            return List.of();
        }
    }

    @BeforeEach
    void startServer() throws Exception {
        manager = new JIPipeRunJobManager(storage, new FakeExecutor(), 2);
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

    private HttpRequest request(String method, String path, byte[] body) {
        return requestFor(base, method, path, body);
    }

    private HttpRequest requestFor(String serverBase, String method, String path, byte[] body) {
        return HttpRequest.newBuilder(URI.create(serverBase + path))
                .header("Authorization", "Bearer " + TOKEN)
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body))
                .timeout(Duration.ofSeconds(30))
                .build();
    }

    private HttpResponse<String> send(String method, String path, byte[] body) throws IOException, InterruptedException {
        return client.send(request(method, path, body), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode parse(HttpResponse<String> response) throws IOException {
        return JsonUtils.getObjectMapper().readTree(response.body());
    }

    private String createSession() throws Exception {
        HttpResponse<String> response = send("POST", "/api/v1/uploads", null);
        assertEquals(201, response.statusCode(), response.body());
        return parse(response).path("uploadId").asText();
    }

    private String completeSession(String uploadId) throws Exception {
        HttpResponse<String> response = send("POST", "/api/v1/uploads/" + uploadId + "/complete", null);
        assertEquals(200, response.statusCode(), response.body());
        return response.body();
    }

    private String putFile(String uploadId, String name, byte[] content) throws Exception {
        return send("PUT", "/api/v1/uploads/" + uploadId + "/" + name, content).body();
    }

    private String submitRun(String projectUploadId, String inputName, String inputUploadId) throws Exception {
        String body = "{\"project\":{\"uploadId\":\"" + projectUploadId + "\"}"
                + (inputUploadId == null ? "" : ",\"inputs\":[{\"name\":\"" + inputName + "\",\"uploadId\":\"" + inputUploadId + "\"}]")
                + "}";
        return send("POST", "/api/v1/runs", body.getBytes(StandardCharsets.UTF_8)).body();
    }

    private void awaitTerminal(String jobId) throws Exception {
        long deadline = System.currentTimeMillis() + 30_000;
        while (!manager.get(jobId).getState().isTerminal()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("job did not finish in time");
            }
            Thread.sleep(10);
        }
    }

    // ===== tests =====

    @Test
    void createSessionReturnsIdAndOpenState() throws Exception {
        HttpResponse<String> response = send("POST", "/api/v1/uploads", null);
        assertEquals(201, response.statusCode(), response.body());
        JsonNode session = parse(response);
        assertTrue(!session.path("uploadId").asText().isBlank());
        assertEquals("OPEN", session.path("state").asText());
    }

    @Test
    void putFileAndCompleteRoundTrip() throws Exception {
        String uploadId = createSession();
        putFile(uploadId, "project.jip", "{}".getBytes(StandardCharsets.UTF_8));
        putFile(uploadId, "raw/a.png", "image".getBytes(StandardCharsets.UTF_8));

        JsonNode completed = parse(send("POST", "/api/v1/uploads/" + uploadId + "/complete", null));
        assertEquals("COMPLETED", completed.path("state").asText());
        assertEquals(2, completed.path("files").size());
        assertTrue(completed.path("files").get(0).path("sha256").asText().length() == 64,
                "sha256 recorded: " + completed.path("files"));

        // Idempotent complete; session readable afterwards.
        assertEquals("COMPLETED", parse(send("POST", "/api/v1/uploads/" + uploadId + "/complete", null)).path("state").asText());
        assertEquals("COMPLETED", parse(send("GET", "/api/v1/uploads/" + uploadId, null)).path("state").asText());
    }

    @Test
    void putToUnknownSessionIs404() throws Exception {
        assertEquals(404, send("PUT", "/api/v1/uploads/no-such/file.txt", "x".getBytes()).statusCode());
    }

    @Test
    void putAfterCompleteIs409() throws Exception {
        String uploadId = createSession();
        putFile(uploadId, "a.txt", "x".getBytes(StandardCharsets.UTF_8));
        completeSession(uploadId);
        assertEquals(409, send("PUT", "/api/v1/uploads/" + uploadId + "/b.txt", "y".getBytes()).statusCode());
    }

    @Test
    void putWithInvalidNameIs400() throws Exception {
        // Backslash separators survive URI normalization (unlike ../, which the HTTP client
        // and Jetty resolve before the servlet runs) and are rejected by the name rules.
        String uploadId = createSession();
        assertEquals(400, send("PUT", "/api/v1/uploads/" + uploadId + "/a%5Cb.txt", "x".getBytes()).statusCode());
        assertFalseExists(storage.resolve("evil.txt"));
    }

    @Test
    void oversizedPutIs413() throws Exception {
        JIPipeRunJobManager smallManager = new JIPipeRunJobManager(storage, new FakeExecutor(), 1);
        RunServer smallServer = new RunServer(new RunServerSettings(storage, "127.0.0.1", 0, 1, TOKEN,
                Duration.ZERO, 16), smallManager);
        smallManager.initialize();
        smallServer.start();
        try {
            String smallBase = "http://127.0.0.1:" + smallServer.getPort();
            HttpResponse<String> create = client.send(
                    requestFor(smallBase, "POST", "/api/v1/uploads", null),
                    HttpResponse.BodyHandlers.ofString());
            String uploadId = JsonUtils.getObjectMapper().readTree(create.body()).path("uploadId").asText();
            HttpResponse<String> response = client.send(
                    requestFor(smallBase, "PUT", "/api/v1/uploads/" + uploadId + "/big.bin", new byte[100]),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(413, response.statusCode(), response.body());
        } finally {
            smallServer.stop();
            smallManager.close();
        }
    }

    @Test
    void submitWithUnknownUploadIdIs400() throws Exception {
        HttpResponse<String> response = send("POST", "/api/v1/runs",
                "{\"project\":{\"uploadId\":\"no-such\"}}".getBytes(StandardCharsets.UTF_8));
        assertEquals(400, response.statusCode(), response.body());
        assertTrue(response.body().contains("BAD_REQUEST"), response.body());
    }

    @Test
    void submitWithOpenSessionIs400() throws Exception {
        String uploadId = createSession();
        putFile(uploadId, "project.jip", "{}".getBytes(StandardCharsets.UTF_8));
        HttpResponse<String> response = send("POST", "/api/v1/runs",
                ("{\"project\":{\"uploadId\":\"" + uploadId + "\"}}").getBytes(StandardCharsets.UTF_8));
        assertEquals(400, response.statusCode(), response.body());
    }

    @Test
    void uploadedProjectAndInputsRunEndToEnd() throws Exception {
        String projectSession = createSession();
        putFile(projectSession, "project.jip", "{}".getBytes(StandardCharsets.UTF_8));
        completeSession(projectSession);
        String inputSession = createSession();
        putFile(inputSession, "blobs.png", "image-data".getBytes(StandardCharsets.UTF_8));
        completeSession(inputSession);

        HttpResponse<String> response = send("POST", "/api/v1/runs",
                ("{\"project\":{\"uploadId\":\"" + projectSession + "\"},"
                        + "\"inputs\":[{\"name\":\"blobs.png\",\"uploadId\":\"" + inputSession + "\"}]}")
                        .getBytes(StandardCharsets.UTF_8));
        assertEquals(201, response.statusCode(), response.body());
        String jobId = parse(response).path("id").asText();
        awaitTerminal(jobId);

        Path projectDir = manager.getJobDirectory(jobId).resolve("project");
        assertTrue(Files.isRegularFile(projectDir.resolve("project.jip")), "project materialized");
        assertTrue(Files.isRegularFile(projectDir.resolve("blobs.png")), "input materialized");
    }

    @Test
    void zipBundleUploadRunsEndToEnd() throws Exception {
        String uploadId = createSession();
        Path zip = storage.resolve("bundle.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("project.jip"));
            out.write("{}".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("raw/a.png"));
            out.write("image".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        putFile(uploadId, "bundle.zip", Files.readAllBytes(zip));
        completeSession(uploadId);

        HttpResponse<String> response = send("POST", "/api/v1/runs",
                ("{\"project\":{\"uploadId\":\"" + uploadId + "\"}}").getBytes(StandardCharsets.UTF_8));
        assertEquals(201, response.statusCode(), response.body());
        String jobId = parse(response).path("id").asText();
        awaitTerminal(jobId);

        Path projectDir = manager.getJobDirectory(jobId).resolve("project");
        assertTrue(Files.isRegularFile(projectDir.resolve("project.jip")), "project from bundle materialized");
        assertTrue(Files.isRegularFile(projectDir.resolve("raw").resolve("a.png")), "bundle content preserved");
    }

    @Test
    void deleteSessionRemovesIt() throws Exception {
        String uploadId = createSession();
        putFile(uploadId, "project.jip", "{}".getBytes(StandardCharsets.UTF_8));
        completeSession(uploadId);

        assertEquals(204, send("DELETE", "/api/v1/uploads/" + uploadId, null).statusCode());
        assertEquals(404, send("GET", "/api/v1/uploads/" + uploadId, null).statusCode());
        assertEquals(400, send("POST", "/api/v1/runs",
                ("{\"project\":{\"uploadId\":\"" + uploadId + "\"}}").getBytes(StandardCharsets.UTF_8)).statusCode());
    }

    private static void assertFalseExists(Path path) {
        assertTrue(!Files.exists(path), path + " must not exist");
    }
}
