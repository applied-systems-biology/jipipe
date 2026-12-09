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

import org.hkijena.jipipe.api.runs.JIPipeRunJobExecutor;
import org.hkijena.jipipe.api.runs.JIPipeRunJobManager;
import org.hkijena.jipipe.api.runs.JIPipeRunJobOutcome;
import org.hkijena.jipipe.api.runs.JIPipeRunOutputArtifact;
import org.hkijena.jipipe.api.runs.JIPipeRunJob;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Integration tests for the security and binding contract (#1449): the
 * {@code X-JIPipe-Endpoint-Secret} header as an alternative to the bearer token, refused
 * unauthenticated requests, the open {@code /health} route, open access when no token is
 * configured, and port resolution via the {@code PortManager} pattern.
 */
class RunServerAuthAndBindingTests {

    private static final String TOKEN = "test-token";

    @TempDir
    Path storage;

    private JIPipeRunJobManager manager;
    private RunServer server;
    private HttpClient client;

    @BeforeEach
    void startServer() throws Exception {
        manager = new JIPipeRunJobManager(storage, new JIPipeRunJobExecutor() {
            @Override
            public JIPipeRunJobOutcome execute(JIPipeRunJob job, Path jobDir) {
                return JIPipeRunJobOutcome.success("u");
            }

            @Override
            public List<JIPipeRunOutputArtifact> listArtifacts(JIPipeRunJob job, Path jobDir) {
                return List.of();
            }
        }, 1);
        manager.initialize();
        server = new RunServer(new RunServerSettings(storage, "127.0.0.1", 0, 1, TOKEN, Duration.ZERO), manager);
        server.start();
        server.markReady();
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    @AfterEach
    void stopServer() {
        server.stop();
        manager.close();
    }

    private HttpResponse<String> get(String path, String headerName, String headerValue)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getPort() + path));
        if (headerName != null) {
            builder.header(headerName, headerValue);
        }
        return client.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void endpointSecretHeaderAuthenticates() throws Exception {
        assertEquals(200, get("/api/v1/server", "X-JIPipe-Endpoint-Secret", TOKEN).statusCode(),
                "the MCP-layer secret header must authenticate like the bearer token");
    }

    @Test
    void wrongEndpointSecretIs401() throws Exception {
        assertEquals(401, get("/api/v1/server", "X-JIPipe-Endpoint-Secret", "nope").statusCode());
    }

    @Test
    void wrongBearerTokenIs401() throws Exception {
        assertEquals(401, get("/api/v1/server", "Authorization", "Bearer nope").statusCode());
    }

    @Test
    void unauthenticatedRequestIs401() throws Exception {
        assertEquals(401, get("/api/v1/server", null, null).statusCode());
    }

    @Test
    void healthIsOpenWithoutToken() throws Exception {
        HttpResponse<String> response = get("/health", null, null);
        assertEquals(200, response.statusCode());
        assertEquals("ok", response.body().trim());
    }

    @Test
    void serverStartsOnAnExplicitPort() throws Exception {
        int port;
        try (ServerSocket probe = new ServerSocket(0)) {
            port = probe.getLocalPort();
        }
        RunServer explicit = new RunServer(new RunServerSettings(storage, "127.0.0.1", port, 1, TOKEN, Duration.ZERO),
                manager);
        try {
            explicit.start();
            assertEquals(port, explicit.getPort(), "the configured port must be bound exactly");
        } finally {
            explicit.stop();
        }
    }

    @Test
    void openAccessWithoutTokenOnLoopback() throws Exception {
        JIPipeRunJobManager openManager = new JIPipeRunJobManager(storage, new JIPipeRunJobExecutor() {
            @Override
            public JIPipeRunJobOutcome execute(JIPipeRunJob job, Path jobDir) {
                return JIPipeRunJobOutcome.success("u");
            }

            @Override
            public List<JIPipeRunOutputArtifact> listArtifacts(JIPipeRunJob job, Path jobDir) {
                return List.of();
            }
        }, 1);
        openManager.initialize();
        RunServer open = new RunServer(new RunServerSettings(storage, "127.0.0.1", 0, 1, null, Duration.ZERO),
                openManager);
        try {
            open.start();
            HttpResponse<String> response = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + open.getPort() + "/api/v1/server")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode(), "without a configured token the loopback server is open");
        } finally {
            open.stop();
            openManager.close();
        }
    }
}
