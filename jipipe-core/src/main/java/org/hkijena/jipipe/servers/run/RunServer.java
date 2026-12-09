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
import org.hkijena.jipipe.api.runs.JIPipeRunJobManager;
import org.hkijena.jipipe.api.runs.JIPipeRunJobNotFoundException;
import org.hkijena.jipipe.api.runs.JIPipeRunManagerClosedException;
import org.hkijena.jipipe.api.runs.JIPipeRunProjectSource;
import org.hkijena.jipipe.api.runs.JIPipeRunProjectSourceKind;
import org.hkijena.jipipe.api.runs.JIPipeRunRequest;
import org.hkijena.jipipe.api.runs.JIPipeRunResult;
import org.hkijena.jipipe.api.runs.JIPipeRunOutputArtifact;
import org.hkijena.jipipe.api.runs.JIPipeRunUploadSession;
import org.hkijena.jipipe.api.servers.ServerLogRingBuffer;
import org.hkijena.jipipe.utils.json.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.eclipse.jetty.ee10.servlet.FilterHolder;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.EnumSet;

/**
 * HTTP transport of the run server: thin mapping between the protocol (design 5) and the
 * {@link JIPipeRunJobManager}. Contains no run logic.
 * <p>
 * Routes (all JSON unless noted; every route except {@code /health} requires the bearer token
 * as {@code Authorization: Bearer} or as {@code X-JIPipe-Endpoint-Secret}):
 * <ul>
 *     <li>{@code GET /health} - liveness, open</li>
 *     <li>{@code GET /api/v1/server} - readiness and capability report</li>
 *     <li>{@code POST /api/v1/runs} - submit (201)</li>
 *     <li>{@code GET /api/v1/runs} - list; {@code GET /api/v1/runs/<id>} - snapshot</li>
 *     <li>{@code POST /api/v1/runs/<id>/cancel} - cancel</li>
 *     <li>{@code DELETE /api/v1/runs/<id>} - delete a terminal job (204)</li>
 *     <li>{@code GET /api/v1/runs/<id>/artifacts} - list; {@code GET /api/v1/runs/<id>/artifacts/<aid>} - download</li>
 *     <li>{@code GET /api/v1/runs/<id>/progress?from=<line>} - NDJSON progress records</li>
 *     <li>{@code GET /api/v1/runs/<id>/stream} - SSE progress stream with {@code Last-Event-ID} resume</li>
 *     <li>{@code GET /api/v1/logs} - the server's own log ring buffer</li>
 *     <li>{@code POST /api/v1/shutdown} - graceful stop (operator convenience, only when enabled)</li>
 * </ul>
 * Progress streaming is an alternative to polling with the same numbering: a record event's
 * {@code id} equals the {@code from} value that resumes after it, so a client can switch
 * between the two without losing events.
 */
public class RunServer {

    private static final ObjectMapper MAPPER = JsonUtils.getObjectMapper();

    private final RunServerSettings settings;
    private final JIPipeRunJobManager jobManager;
    private final ServerLogRingBuffer logs = new ServerLogRingBuffer(2000);
    private final Server jettyServer = new Server();
    private final ServerConnector connector;
    private final org.hkijena.jipipe.api.servers.PortManager portManager = new org.hkijena.jipipe.api.servers.PortManager();
    private volatile boolean ready = false;
    private volatile boolean stopping = false;
    private java.util.concurrent.ScheduledExecutorService sweeper;

    public RunServer(RunServerSettings settings, JIPipeRunJobManager jobManager) {
        this.settings = settings;
        this.jobManager = jobManager;
        connector = new ServerConnector(jettyServer);
        connector.setHost(settings.bindHost());
        // Port resolution via the PortManager pattern (design 9): an explicit port is bound
        // as configured (and tracked), port 0 gets a tracked OS-assigned free port. The
        // actually bound port is in the discovery file either way.
        if (settings.port() == 0) {
            connector.setPort(portManager.assignFreePort());
        } else {
            portManager.reservePort(settings.port());
            connector.setPort(settings.port());
        }
        jettyServer.addConnector(connector);
    }

    /**
     * Binds the listener and installs the servlets. The manager must be initialized already;
     * readiness is flipped by {@link #markReady()} once reclaim finished.
     */
    public void start() throws Exception {
        // Retention sweep before the listener opens (design 4.6): expired terminal jobs and
        // upload sessions from previous runs are removed first.
        int swept = jobManager.sweepExpired(settings.retention());
        if (swept > 0) {
            logs.add("info", "Retention sweep removed " + swept + " expired job(s)/upload session(s)");
        }
        ServletContextHandler handler = new ServletContextHandler();
        handler.setContextPath("/");
        handler.addFilter(new FilterHolder(new BearerTokenFilter()), "/*", EnumSet.of(DispatcherType.REQUEST));
        handler.addServlet(new ServletHolder(new HealthServlet()), "/health");
        handler.addServlet(new ServletHolder(new ServerServlet()), "/api/v1/server");
        handler.addServlet(new ServletHolder(new RunsServlet()), "/api/v1/runs");
        handler.addServlet(new ServletHolder(new RunServlet()), "/api/v1/runs/*");
        handler.addServlet(new ServletHolder(new UploadsServlet()), "/api/v1/uploads/*");
        handler.addServlet(new ServletHolder(new LogsServlet()), "/api/v1/logs");
        handler.addServlet(new ServletHolder(new ShutdownServlet()), "/api/v1/shutdown");
        jettyServer.setHandler(handler);
        jettyServer.start();
        startSweeper();
        logs.add("info", "Run server listening on " + settings.bindHost() + ":" + getPort()
                + (settings.token() != null ? " (bearer token required)" : " (open access; loopback only)"));
    }

    /**
     * Flips the readiness flag after the job manager finished reclaim. Between
     * {@link #start()} and this call, {@code /api/v1/server} reports {@code starting}.
     */
    public void markReady() {
        ready = true;
        logs.add("info", "Run server ready");
    }

    public void stop() {
        if (stopping) {
            return;
        }
        stopping = true;
        logs.add("info", "Run server stopping");
        if (sweeper != null) {
            sweeper.shutdownNow();
        }
        // Graceful shutdown (design 10.3): drain (or cancel) the jobs while the listener is
        // still up so concurrent submits see 503, then stop the listener.
        try {
            jobManager.close(settings.drainTimeout());
        } catch (Exception e) {
            logs.add("warn", "Job manager close failed: " + describe(e));
        }
        try {
            jettyServer.stop();
        } catch (Exception e) {
            logs.add("warn", "Run server stop failed: " + describe(e));
        }
        portManager.releasePort(connector.getLocalPort());
    }

    /**
     * Periodic retention sweep (design 4.6): terminal jobs and upload sessions older than
     * the retention window are removed.
     */
    private void startSweeper() {
        sweeper = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "jipipe-run-retention-sweep");
            thread.setDaemon(true);
            return thread;
        });
        long seconds = Math.max(1, settings.sweepInterval().getSeconds());
        sweeper.scheduleWithFixedDelay(() -> {
            try {
                int removed = jobManager.sweepExpired(settings.retention());
                if (removed > 0) {
                    logs.add("info", "Retention sweep removed " + removed + " expired job(s)/upload session(s)");
                }
            } catch (Exception e) {
                logs.add("warn", "Retention sweep failed: " + describe(e));
            }
        }, seconds, seconds, java.util.concurrent.TimeUnit.SECONDS);
    }

    /**
     * @return the actually bound port (differs from the configured one when it was 0)
     */
    public int getPort() {
        return connector.getLocalPort();
    }

    public ServerLogRingBuffer getLogs() {
        return logs;
    }

    // ===== servlets =====

    private class HealthServlet extends HttpServlet {
        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
            response.setContentType("text/plain; charset=utf-8");
            response.setStatus(200);
            response.getWriter().write("ok");
        }
    }

    private class LogsServlet extends HttpServlet {
        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
            respondJson(response, 200, MAPPER.valueToTree(logs.getAll()));
        }
    }

    private class ServerServlet extends HttpServlet {
        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
            ObjectNode node = MAPPER.createObjectNode();
            node.put("state", stopping ? "stopping" : (ready ? "ready" : "starting"));
            node.put("jipipe-version", org.hkijena.jipipe.JIPipe.getJIPipeVersion());
            node.put("schema-version", JIPipeRunJob.SCHEMA_VERSION);
            node.put("worker-limit", settings.workerLimit());
            node.put("busy-workers", jobManager.getRunningCount());
            node.put("queued", jobManager.getQueuedCount());
            node.put("storage-root", settings.storageRoot().toString());
            ArrayNode features = node.putArray("features");
            features.add("uploads");
            features.add("progress-polling");
            features.add("progress-streaming");
            if (settings.allowShutdown()) {
                features.add("shutdown");
            }
            respondJson(response, 200, node);
        }
    }

    /**
     * Operator convenience (design 10.2): {@code POST /api/v1/shutdown} triggers a graceful
     * stop (drain per configuration, then the listener goes down). Off by default; when the
     * flag is not set, the route answers 404.
     */
    private class ShutdownServlet extends HttpServlet {
        @Override
        protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
            if (!settings.allowShutdown()) {
                respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown route");
                return;
            }
            respondJson(response, 202, MAPPER.createObjectNode().put("status", "shutting-down"));
            logs.add("info", "Shutdown requested via POST /api/v1/shutdown");
            Thread thread = new Thread(RunServer.this::stop, "Run-Server-Shutdown-Request");
            thread.setDaemon(true);
            thread.start();
        }
    }

    /**
     * Routes under {@code /api/v1/runs/*}: the collection itself (POST submit, GET list) is
     * matched on {@code getServletPath()}; everything else ({@code /<id>}, {@code /<id>/cancel},
     * {@code /<id>/artifacts[/<aid>]}, {@code /<id>/progress}, {@code /<id>/stream}) is
     * dispatched here.
     */
    private class RunsServlet extends HttpServlet {
        @Override
        protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
            if (!isCollection(request)) {
                respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown route");
                return;
            }
            handleSubmit(request, response);
        }

        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
            if (isCollection(request)) {
                handleList(response);
                return;
            }
            respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown route");
        }
    }

    private class RunServlet extends HttpServlet {
        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
            String id = jobIdOf(request);
            String tail = tailOf(request, id);
            switch (tail) {
                case "" -> handleGet(id, response);
                case "artifacts" -> handleArtifacts(id, response);
                case "progress" -> handleProgress(id, request, response);
                case "stream" -> handleStream(id, request, response);
                default -> {
                    if (tail.startsWith("artifacts/")) {
                        handleArtifactDownload(id, tail.substring("artifacts/".length()), response);
                        return;
                    }
                    respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown route");
                }
            }
        }

        @Override
        protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
            String id = jobIdOf(request);
            String tail = tailOf(request, id);
            if (tail.equals("cancel")) {
                handleCancel(id, response);
                return;
            }
            respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown route");
        }

        @Override
        protected void doDelete(HttpServletRequest request, HttpServletResponse response) throws IOException {
            String id = jobIdOf(request);
            String tail = tailOf(request, id);
            if (tail.isEmpty()) {
                handleDelete(id, response);
                return;
            }
            respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown route");
        }
    }

    // ===== handlers =====

    private boolean isCollection(HttpServletRequest request) {
        return request.getServletPath().equals("/api/v1/runs")
                && (request.getPathInfo() == null || request.getPathInfo().equals("/"));
    }

    private void handleSubmit(HttpServletRequest request, HttpServletResponse response) throws IOException {
        byte[] body = request.getInputStream().readAllBytes();
        JIPipeRunJob job;
        try {
            JIPipeRunRequest runRequest = parseRequest(MAPPER.readTree(body));
            job = jobManager.submit(runRequest, request.getHeader("Idempotency-Key"));
        } catch (JIPipeRunManagerClosedException e) {
            respondError(response, RunServerApiException.Code.UNAVAILABLE, e.getMessage());
            return;
        } catch (RunServerApiException e) {
            respondError(response, e);
            return;
        } catch (IOException e) {
            respondError(response, RunServerApiException.Code.UNPROCESSABLE,
                    "Could not materialize the job: " + describe(e));
            return;
        }
        response.setStatus(201);
        response.setHeader("Location", "/api/v1/runs/" + job.getId());
        respondJson(response, 201, toJson(job));
    }

    private void handleList(HttpServletResponse response) throws IOException {
        ArrayNode array = MAPPER.createArrayNode();
        for (JIPipeRunJob job : jobManager.list()) {
            array.add(toJson(job));
        }
        ObjectNode node = MAPPER.createObjectNode();
        node.set("jobs", array);
        respondJson(response, 200, node);
    }

    private void handleGet(String id, HttpServletResponse response) throws IOException {
        var job = jobManager.find(id);
        if (job.isEmpty()) {
            respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown run id '" + id + "'");
            return;
        }
        respondJson(response, 200, toJson(job.get()));
    }

    private void handleCancel(String id, HttpServletResponse response) throws IOException {
        try {
            JIPipeRunJob job = jobManager.cancel(id);
            if (job.getState() == org.hkijena.jipipe.api.runs.JIPipeRunJobState.RUNNING
                    && job.isCancelRequested()) {
                respondJson(response, 202, toJson(job));
            } else {
                respondJson(response, 200, toJson(job));
            }
        } catch (JIPipeRunJobNotFoundException e) {
            respondError(response, RunServerApiException.Code.NOT_FOUND, e.getMessage());
        } catch (org.hkijena.jipipe.api.runs.JIPipeRunJobConflictException e) {
            respondError(response, RunServerApiException.Code.CONFLICT, e.getMessage());
        }
    }

    private void handleDelete(String id, HttpServletResponse response) throws IOException {
        try {
            jobManager.delete(id);
            response.setStatus(204);
        } catch (JIPipeRunJobNotFoundException e) {
            respondError(response, RunServerApiException.Code.NOT_FOUND, e.getMessage());
        } catch (org.hkijena.jipipe.api.runs.JIPipeRunJobConflictException e) {
            respondError(response, RunServerApiException.Code.CONFLICT, e.getMessage());
        } catch (IOException e) {
            respondError(response, RunServerApiException.Code.INTERNAL, describe(e));
        }
    }

    private void handleArtifacts(String id, HttpServletResponse response) throws IOException {
        var job = jobManager.find(id);
        if (job.isEmpty()) {
            respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown run id '" + id + "'");
            return;
        }
        JIPipeRunResult result = job.get().getResult();
        ArrayNode array = MAPPER.createArrayNode();
        if (result != null) {
            for (JIPipeRunOutputArtifact artifact : result.getArtifacts()) {
                ObjectNode node = MAPPER.createObjectNode();
                node.put("id", artifact.getId());
                node.put("name", artifact.getName());
                node.put("kind", artifact.getKind());
                node.put("size", artifact.getSize());
                node.put("sha256", artifact.getSha256());
                array.add(node);
            }
        }
        ObjectNode node = MAPPER.createObjectNode();
        node.set("artifacts", array);
        respondJson(response, 200, node);
    }

    private void handleArtifactDownload(String id, String artifactId, HttpServletResponse response) throws IOException {
        var job = jobManager.find(id);
        if (job.isEmpty() || job.get().getResult() == null) {
            respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown run id or no result yet");
            return;
        }
        JIPipeRunOutputArtifact target = null;
        for (JIPipeRunOutputArtifact artifact : job.get().getResult().getArtifacts()) {
            if (artifact.getId().equals(artifactId)) {
                target = artifact;
                break;
            }
        }
        if (target == null) {
            respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown artifact id");
            return;
        }
        // The id is base64 of the relative name; decode and re-validate against traversal.
        String name = new String(java.util.Base64.getUrlDecoder().decode(artifactId), StandardCharsets.UTF_8);
        if (name.contains("..") || name.startsWith("/")) {
            respondError(response, RunServerApiException.Code.BAD_REQUEST, "Invalid artifact id");
            return;
        }
        Path file = jobManager.getJobDirectory(id).resolve("output").resolve(name).normalize();
        if (!file.startsWith(jobManager.getJobDirectory(id).resolve("output")) || !Files.isRegularFile(file)) {
            respondError(response, RunServerApiException.Code.NOT_FOUND, "Artifact not found");
            return;
        }
        response.setContentType("application/octet-stream");
        response.setHeader("Content-Disposition", "attachment; filename=\"" + fileNameOf(name) + "\"");
        if (target.getSha256() != null) {
            response.setHeader("X-Checksum-Sha256", target.getSha256());
        }
        response.setContentLengthLong(Files.size(file));
        Files.copy(file, response.getOutputStream());
    }

    private void handleProgress(String id, HttpServletRequest request, HttpServletResponse response) throws IOException {
        var job = jobManager.find(id);
        if (job.isEmpty()) {
            respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown run id '" + id + "'");
            return;
        }
        long from = parseFrom(request);
        String runUuid = job.get().getResult() == null ? null : job.get().getResult().getRunUuid();
        // While the job runs, the store lives under the project's temporary base (a random
        // subdirectory of <jobDir>/JIPipe.tmp.dir, cached per project); once the job settled,
        // the executor moved it into <jobDir>/logs/. Resolution is shared with the stream
        // endpoint and finds the live store by pattern (one run per job directory).
        Path ndjson = RunProgressStreamer.resolveProgressStore(jobManager.getJobDirectory(id), runUuid);
        ObjectNode node = MAPPER.createObjectNode();
        node.put("state", job.get().getState().name());
        node.put("available", ndjson != null);
        node.put("from", from);
        ArrayNode records = node.putArray("records");
        long[] to = {from};
        if (ndjson != null) {
            try (var lines = Files.lines(ndjson)) {
                // Bounded read: at most 10000 records per call so a client cannot stall the server.
                lines.skip(from).limit(10000).forEach(line -> {
                    try {
                        records.add(MAPPER.readTree(line));
                    } catch (IOException e) {
                        // A torn final line (crash mid-write) is skipped; the store is append-only
                        // so everything before it is valid.
                        return;
                    }
                    to[0]++;
                });
            }
        }
        node.put("to", to[0]);
        respondJson(response, 200, node);
    }

    /**
     * The SSE progress stream (spec 8.3): one event per progress record with
     * {@code id:} = the from value a reconnecting client resumes with, state events on job
     * state changes, and a terminal end event carrying the final job snapshot. Reconnects via
     * the standard {@code Last-Event-ID} header (or an explicit {@code ?from=} parameter).
     * The stream is written from the request thread; heartbeats keep proxies from closing an
     * idle stream, and a client disconnect ends it through the failed write.
     */
    private void handleStream(String id, HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (jobManager.find(id).isEmpty()) {
            respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown run id '" + id + "'");
            return;
        }
        long from;
        try {
            from = parseFrom(request);
        } catch (RunServerApiException e) {
            respondError(response, e);
            return;
        }
        response.setStatus(200);
        response.setContentType("text/event-stream");
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");
        var writer = response.getWriter();
        writer.write("retry: 3000\n\n");
        writer.flush();

        long[] lastWrite = {System.currentTimeMillis()};
        RunProgressStreamer streamer = new RunProgressStreamer(
                () -> jobManager.find(id).orElse(null),
                jobManager.getJobDirectory(id),
                from,
                java.time.Duration.ofMillis(250),
                () -> false);
        streamer.stream(new RunProgressStreamer.Listener() {
            @Override
            public void record(long recordId, String jsonLine) throws IOException {
                writer.write("id: " + recordId + "\nevent: record\ndata: " + jsonLine + "\n\n");
                writer.flush();
                lastWrite[0] = System.currentTimeMillis();
            }

            @Override
            public void state(long eventId, JIPipeRunJob job) throws IOException {
                writer.write("id: " + eventId + "\nevent: state\ndata: " + stateJson(job) + "\n\n");
                writer.flush();
                lastWrite[0] = System.currentTimeMillis();
            }

            @Override
            public void end(long eventId, JIPipeRunJob job) throws IOException {
                writer.write("id: " + eventId + "\nevent: end\ndata: " + MAPPER.writeValueAsString(toJson(job)) + "\n\n");
                writer.flush();
            }

            @Override
            public void idle(long eventId) throws IOException {
                if (System.currentTimeMillis() - lastWrite[0] > 15_000) {
                    writer.write(": hb\n\n");
                    writer.flush();
                }
            }
        });
    }

    /**
     * @return the resume offset: an explicit {@code ?from=} parameter, else the standard SSE
     * {@code Last-Event-ID} header, else 0
     */
    private static long parseFrom(HttpServletRequest request) {
        String fromParam = request.getParameter("from");
        if (fromParam != null) {
            return parseOffset(fromParam, "from");
        }
        String lastEventId = request.getHeader("Last-Event-ID");
        if (lastEventId != null) {
            return parseOffset(lastEventId, "Last-Event-ID");
        }
        return 0;
    }

    private static long parseOffset(String value, String what) {
        try {
            long parsed = Long.parseLong(value.trim());
            if (parsed < 0) {
                throw new NumberFormatException(value);
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new RunServerApiException(RunServerApiException.Code.BAD_REQUEST,
                    "'" + what + "' must be a non-negative integer: " + value);
        }
    }

    /**
     * Upload session endpoints (spec 5.5): {@code POST /api/v1/uploads} creates a session,
     * {@code PUT /api/v1/uploads/<id>/<name>} stores one file (relative name; {@code *.zip}
     * is unpacked verbatim), {@code POST /api/v1/uploads/<id>/complete} makes the session
     * referenceable, {@code GET} reads it, {@code DELETE} removes it (client-driven cleanup;
     * expiry sweeping is #1448). Per-request size is limited ({@code 413}).
     */
    private class UploadsServlet extends HttpServlet {

        @Override
        protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
            String pathInfo = request.getPathInfo();
            if (pathInfo == null || pathInfo.equals("/")) {
                respondJson(response, 201, toJson(jobManager.getUploadStore().create()));
                return;
            }
            String uploadId = sessionIdOf(pathInfo);
            if (uploadId.isEmpty() || !pathInfo.equals("/" + uploadId + "/complete")) {
                respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown route");
                return;
            }
            try {
                respondJson(response, 200, toJson(jobManager.getUploadStore().complete(uploadId)));
            } catch (IOException e) {
                respondError(response, RunServerApiException.Code.NOT_FOUND, describe(e));
            }
        }

        @Override
        protected void doPut(HttpServletRequest request, HttpServletResponse response) throws IOException {
            String pathInfo = request.getPathInfo();
            String uploadId = sessionIdOf(pathInfo == null ? "" : pathInfo);
            String name = fileNameOf(pathInfo, uploadId);
            if (uploadId.isEmpty() || name.isEmpty()) {
                respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown route");
                return;
            }
            if (jobManager.getUploadStore().find(uploadId).isEmpty()) {
                respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown upload session '" + uploadId + "'");
                return;
            }
            if (request.getContentLengthLong() > settings.maxUploadBytes()) {
                respondError(response, RunServerApiException.Code.PAYLOAD_TOO_LARGE,
                        "Upload exceeds the limit of " + settings.maxUploadBytes() + " bytes");
                return;
            }
            try {
                JIPipeRunUploadSession session = jobManager.getUploadStore()
                        .addFile(uploadId, name, new BoundedInputStream(request.getInputStream(), settings.maxUploadBytes()));
                respondJson(response, 200, toJson(session));
            } catch (UploadTooLargeException e) {
                respondError(response, RunServerApiException.Code.PAYLOAD_TOO_LARGE, e.getMessage());
            } catch (IllegalArgumentException e) {
                respondError(response, RunServerApiException.Code.BAD_REQUEST, e.getMessage());
            } catch (IllegalStateException e) {
                respondError(response, RunServerApiException.Code.CONFLICT, e.getMessage());
            } catch (IOException e) {
                respondError(response, RunServerApiException.Code.INTERNAL, describe(e));
            }
        }

        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
            String uploadId = sessionIdOf(request.getPathInfo() == null ? "" : request.getPathInfo());
            if (uploadId.isEmpty()) {
                respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown route");
                return;
            }
            var session = jobManager.getUploadStore().find(uploadId);
            if (session.isEmpty()) {
                respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown upload session '" + uploadId + "'");
                return;
            }
            respondJson(response, 200, toJson(session.get()));
        }

        @Override
        protected void doDelete(HttpServletRequest request, HttpServletResponse response) throws IOException {
            String uploadId = sessionIdOf(request.getPathInfo() == null ? "" : request.getPathInfo());
            if (uploadId.isEmpty()) {
                respondError(response, RunServerApiException.Code.NOT_FOUND, "Unknown route");
                return;
            }
            jobManager.getUploadStore().delete(uploadId);
            response.setStatus(204);
        }

        /**
         * @return the first path segment (the session id), or empty for malformed paths
         */
        private String sessionIdOf(String pathInfo) {
            if (pathInfo == null || pathInfo.length() < 2) {
                return "";
            }
            String rest = pathInfo.substring(1);
            int slash = rest.indexOf('/');
            return slash < 0 ? rest : rest.substring(0, slash);
        }

        /**
         * @return everything after {@code /<uploadId>/} (the relative file name), or empty
         */
        private String fileNameOf(String pathInfo, String uploadId) {
            if (pathInfo == null || uploadId.isEmpty()) {
                return "";
            }
            String prefix = "/" + uploadId + "/";
            if (!pathInfo.startsWith(prefix)) {
                return "";
            }
            return pathInfo.substring(prefix.length());
        }
    }

    /**
     * Marks an upload that exceeds the per-request limit ({@code 413}).
     */
    private static class UploadTooLargeException extends IOException {
        UploadTooLargeException(String message) {
            super(message);
        }
    }

    /**
     * Guards the per-request upload limit while streaming (a content-length check alone
     * cannot cover chunked requests).
     */
    private static class BoundedInputStream extends java.io.FilterInputStream {
        private final long limit;
        private long read;

        BoundedInputStream(InputStream in, long limit) {
            super(in);
            this.limit = limit;
        }

        private void account(long bytes) throws IOException {
            read += bytes;
            if (read > limit) {
                throw new UploadTooLargeException("Upload exceeds the limit of " + limit + " bytes");
            }
        }

        @Override
        public int read() throws IOException {
            int result = super.read();
            if (result >= 0) {
                account(1);
            }
            return result;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int result = super.read(b, off, len);
            if (result > 0) {
                account(result);
            }
            return result;
        }
    }

    /**
     * A session referenced from a run request must exist and be completed (spec 4.4: a bad
     * upload id is rejected at submit time with 400 and produces no job).
     */
    private void requireCompletedUpload(String uploadId) {
        java.util.Optional<JIPipeRunUploadSession> session;
        try {
            session = jobManager.getUploadStore().find(uploadId);
        } catch (IOException e) {
            throw new RunServerApiException(RunServerApiException.Code.BAD_REQUEST, describe(e));
        }
        if (session.isEmpty()) {
            throw new RunServerApiException(RunServerApiException.Code.BAD_REQUEST,
                    "Unknown upload session '" + uploadId + "'");
        }
        if (session.get().getState() != JIPipeRunUploadSession.State.COMPLETED) {
            throw new RunServerApiException(RunServerApiException.Code.BAD_REQUEST,
                    "Upload session '" + uploadId + "' is " + session.get().getState() + ", not completed");
        }
    }

    private ObjectNode stateJson(JIPipeRunJob job) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("state", job.getState().name());
        node.put("runUuid", job.getResult() == null ? null : job.getResult().getRunUuid());
        return node;
    }

    private ObjectNode toJson(JIPipeRunUploadSession session) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("uploadId", session.getId());
        node.put("state", session.getState().name());
        node.put("createdAt", session.getCreatedAt().toString());
        ArrayNode files = node.putArray("files");
        for (JIPipeRunUploadSession.StoredFile file : session.getFiles()) {
            ObjectNode entry = files.addObject();
            entry.put("name", file.name());
            entry.put("size", file.size());
            entry.put("sha256", file.sha256());
        }
        return node;
    }

    // ===== request parsing and serialization =====

    private JIPipeRunRequest parseRequest(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw new RunServerApiException(RunServerApiException.Code.BAD_REQUEST, "Body must be a JSON object");
        }
        JsonNode project = node.path("project");
        JIPipeRunProjectSource source;
        if (project.hasNonNull("path")) {
            source = JIPipeRunProjectSource.forPath(Path.of(project.path("path").asText()));
        } else if (project.hasNonNull("uploadId")) {
            requireCompletedUpload(project.path("uploadId").asText());
            source = JIPipeRunProjectSource.forUpload(project.path("uploadId").asText());
        } else {
            throw new RunServerApiException(RunServerApiException.Code.BAD_REQUEST,
                    "Request requires project.path or project.uploadId");
        }
        JIPipeRunRequest.Builder builder = JIPipeRunRequest.builder(source);
        JsonNode parameters = node.path("parameters");
        if (parameters.isObject()) {
            parameters.fields().forEachRemaining(entry -> builder.parameter(entry.getKey(), entry.getValue().asText()));
        }
        JsonNode userPaths = node.path("userPaths");
        if (userPaths.isObject()) {
            userPaths.fields().forEachRemaining(entry -> builder.userPath(entry.getKey(), entry.getValue().asText()));
        }
        JsonNode labels = node.path("labels");
        if (labels.isObject()) {
            labels.fields().forEachRemaining(entry -> builder.label(entry.getKey(), entry.getValue().asText()));
        }
        if (node.hasNonNull("numThreads")) {
            int numThreads = node.path("numThreads").asInt();
            if (numThreads < 1) {
                throw new RunServerApiException(RunServerApiException.Code.BAD_REQUEST, "numThreads must be >= 1");
            }
            builder.numThreads(numThreads);
        }
        if (node.hasNonNull("storeToDisk")) {
            try {
                builder.storeToDisk(org.hkijena.jipipe.api.runs.JIPipeRunStoreToDisk
                        .valueOf(node.path("storeToDisk").asText()));
            } catch (IllegalArgumentException e) {
                throw new RunServerApiException(RunServerApiException.Code.BAD_REQUEST,
                        "storeToDisk must be one of ALL, NONE, ONLY_COMPARTMENT_OUTPUTS");
            }
        }
        for (JsonNode input : node.path("inputs")) {
            String name = input.path("name").asText(null);
            if (name == null) {
                throw new RunServerApiException(RunServerApiException.Code.BAD_REQUEST,
                        "Each input requires a name");
            }
            try {
                if (input.hasNonNull("uploadId")) {
                    requireCompletedUpload(input.path("uploadId").asText());
                    builder.input(org.hkijena.jipipe.api.runs.JIPipeRunInputArtifact.fromUpload(name,
                            input.path("uploadId").asText()));
                } else if (input.hasNonNull("path")) {
                    builder.input(org.hkijena.jipipe.api.runs.JIPipeRunInputArtifact.fromPath(name,
                            input.path("path").asText()));
                } else {
                    throw new RunServerApiException(RunServerApiException.Code.BAD_REQUEST,
                            "Each input requires a path or uploadId");
                }
            } catch (IllegalArgumentException e) {
                throw new RunServerApiException(RunServerApiException.Code.BAD_REQUEST, e.getMessage());
            }
        }
        return builder.build();
    }

    private ObjectNode toJson(JIPipeRunJob job) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", job.getId());
        node.put("schemaVersion", job.getSchemaVersion());
        node.put("state", job.getState().name());
        node.put("cancelRequested", job.isCancelRequested());
        node.put("createdAt", job.getCreatedAt().toString());
        node.put("startedAt", job.getStartedAt() == null ? null : job.getStartedAt().toString());
        node.put("finishedAt", job.getFinishedAt() == null ? null : job.getFinishedAt().toString());
        node.put("failure", job.getFailure());

        ObjectNode request = node.putObject("request");
        ObjectNode project = request.putObject("project");
        project.put("kind", job.getRequest().getProject().getKind().name());
        project.put("path", job.getRequest().getProject().getPath() == null
                ? null : job.getRequest().getProject().getPath().toString());
        project.put("uploadId", job.getRequest().getProject().getUploadId());
        ObjectNode parameters = request.putObject("parameters");
        job.getRequest().getParameters().forEach(parameters::put);
        ObjectNode userPaths = request.putObject("userPaths");
        job.getRequest().getUserPaths().forEach(userPaths::put);
        ObjectNode labels = request.putObject("labels");
        job.getRequest().getLabels().forEach(labels::put);
        request.put("numThreads", job.getRequest().getNumThreads());
        request.put("storeToDisk", job.getRequest().getStoreToDisk().name());

        if (job.getResult() != null) {
            ObjectNode result = node.putObject("result");
            result.put("runUuid", job.getResult().getRunUuid());
            result.put("failure", job.getResult().getFailure());
            ArrayNode artifacts = result.putArray("artifacts");
            for (JIPipeRunOutputArtifact artifact : job.getResult().getArtifacts()) {
                ObjectNode a = artifacts.addObject();
                a.put("id", artifact.getId());
                a.put("name", artifact.getName());
                a.put("kind", artifact.getKind());
                a.put("size", artifact.getSize());
                a.put("sha256", artifact.getSha256());
            }
        }
        return node;
    }

    // ===== routing helpers =====

    private String jobIdOf(HttpServletRequest request) {
        String pathInfo = request.getPathInfo();
        if (pathInfo == null || pathInfo.length() < 2) {
            return "";
        }
        return pathInfo.substring(1).split("/", 2)[0];
    }

    private String tailOf(HttpServletRequest request, String jobId) {
        String pathInfo = request.getPathInfo();
        if (pathInfo == null) {
            return "";
        }
        String prefix = "/" + jobId;
        if (!pathInfo.startsWith(prefix)) {
            return "";
        }
        String tail = pathInfo.substring(prefix.length());
        // "/cancel", "/artifacts/<aid>", "" -> "cancel", "artifacts/<aid>", ""
        return tail.startsWith("/") ? tail.substring(1) : tail;
    }

    private static String fileNameOf(String relativeName) {
        int slash = relativeName.lastIndexOf('/');
        return slash >= 0 ? relativeName.substring(slash + 1) : relativeName;
    }

    // ===== auth and errors =====

    private class BearerTokenFilter implements Filter {
        @Override
        public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse, FilterChain chain)
                throws IOException, ServletException {
            String token = settings.token();
            if (token != null) {
                HttpServletRequest request = (HttpServletRequest) servletRequest;
                String path = request.getServletPath();
                if (!path.equals("/health")) {
                    HttpServletResponse response = (HttpServletResponse) servletResponse;
                    // The bearer token is accepted as Authorization: Bearer or as the MCP
                    // layer's X-JIPipe-Endpoint-Secret header, so a client can reuse its MCP
                    // plumbing (design 9).
                    String secretHeader = request.getHeader("X-JIPipe-Endpoint-Secret");
                    boolean authenticated;
                    if (secretHeader != null) {
                        authenticated = constantTimeEquals(token, secretHeader);
                    } else {
                        String header = request.getHeader("Authorization");
                        authenticated = header != null && header.startsWith("Bearer ")
                                && constantTimeEquals(token, header.substring("Bearer ".length()));
                    }
                    if (!authenticated) {
                        logs.add("warn", "Rejected unauthenticated request for " + path);
                        response.sendError(401);
                        return;
                    }
                }
            }
            chain.doFilter(servletRequest, servletResponse);
        }
    }

    private void respondError(HttpServletResponse response, RunServerApiException e) throws IOException {
        respondError(response, e.getCode(), e.getMessage());
    }

    private void respondError(HttpServletResponse response, RunServerApiException.Code code, String message)
            throws IOException {
        int status = new RunServerApiException(code, message).getHttpStatus();
        ObjectNode error = MAPPER.createObjectNode();
        error.put("code", code.name());
        error.put("message", message == null ? "" : message);
        ObjectNode node = MAPPER.createObjectNode();
        node.set("error", error);
        respondJson(response, status, node);
    }

    private void respondJson(HttpServletResponse response, int status, JsonNode body) throws IOException {
        byte[] bytes = MAPPER.writeValueAsBytes(body);
        response.setContentType("application/json");
        response.setStatus(status);
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
    }

    private static boolean constantTimeEquals(String expected, String provided) {
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), provided.getBytes(StandardCharsets.UTF_8));
    }

    private static String describe(Throwable throwable) {
        return throwable.getMessage() != null ? throwable.getMessage() : throwable.getClass().getName();
    }
}