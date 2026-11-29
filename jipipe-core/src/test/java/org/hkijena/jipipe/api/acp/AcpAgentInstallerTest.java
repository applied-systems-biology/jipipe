package org.hkijena.jipipe.api.acp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.List;
import java.security.MessageDigest;
import static org.junit.jupiter.api.Assertions.*;

class AcpAgentInstallerTest {
    @Test
    void rejectsMismatchedSha256(@TempDir Path root) throws Exception {
        Path archive = root.resolve("a.tar.gz");
        Files.writeString(archive, "not-a-real-tarball");
        String real = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(archive)));
        // real hash matches, so this passes; separate negative test asserts mismatch throws
        assertDoesNotThrow(() -> AcpAgentInstaller.verifySha256(archive, real));
        assertThrows(java.io.IOException.class, () -> AcpAgentInstaller.verifySha256(archive, "0000"));
    }

    @Test
    void launchConfigForUsesNodeEnvironmentNpx(@TempDir Path dir) throws Exception {
        String json = "{\"agents\":[{\"id\":\"pkg-agent\",\"name\":\"Pkg\",\"version\":\"1.0\","
                + "\"distribution\":{\"npx\":{\"package\":\"some-agent@1.0\",\"args\":[\"--acp\"]}}}]}";
        var entry = AcpAgentCatalog.parse(json).get(0);
        Path npx = dir.resolve("npx");
        Files.writeString(npx, "#!/bin/sh\n");

        AcpLaunchConfig config = AcpAgentInstaller.launchConfigFor(entry, null, npx);
        assertEquals(npx.toString(), config.getCommand());
        assertEquals(java.util.List.of("some-agent@1.0", "--acp"), config.getArgs());
        assertNull(AcpAgentInstaller.launchConfigFor(entry, null, null));
    }

    @Test
    void binaryLaunchConfigUsesThePlatformArgs(@TempDir Path dir) {
        // Regression pin for the acp:agent:opencode 60 s initialize timeout:
        // the registry declares args: ["acp"] for opencode's binary. Launching
        // without them starts the interactive TUI, which never answers ACP.
        String json = "{\"agents\":[{\"id\":\"opencode\",\"name\":\"OpenCode\",\"version\":\"2.3.2\","
                + "\"distribution\":{\"binary\":{\"" + AcpAgentInstaller.currentPlatformKey() + "\":"
                + "{\"archive\":\"https://example.invalid/opencode.tar.gz\",\"cmd\":\"./opencode\","
                + "\"args\":[\"acp\"],\"sha256\":\"00\"}}}}]}";
        var entry = AcpAgentCatalog.parse(json).get(0);
        Path binary = dir.resolve("opencode");

        AcpLaunchConfig config = AcpAgentInstaller.launchConfigFor(entry, binary, null);
        assertEquals(binary.toString(), config.getCommand());
        assertEquals(List.of("acp"), config.getArgs());
    }

    @Test
    void binaryLaunchConfigWithoutDeclaredArgsPassesNone(@TempDir Path dir) {
        String json = "{\"agents\":[{\"id\":\"bare\",\"name\":\"Bare\",\"version\":\"1.0\","
                + "\"distribution\":{\"binary\":{\"" + AcpAgentInstaller.currentPlatformKey() + "\":"
                + "{\"archive\":\"https://example.invalid/bare.tar.gz\",\"cmd\":\"./bare\",\"sha256\":\"00\"}}}}]}";
        var entry = AcpAgentCatalog.parse(json).get(0);

        AcpLaunchConfig config = AcpAgentInstaller.launchConfigFor(entry, dir.resolve("bare"), null);
        assertEquals(List.of(), config.getArgs());
    }

    @Test
    void downloadFollowsRedirects(@TempDir Path userDir) throws Exception {
        java.io.ByteArrayOutputStream tarBytes = new java.io.ByteArrayOutputStream();
        try (var gzip = new java.util.zip.GZIPOutputStream(tarBytes);
             var tar = new org.apache.commons.compress.archivers.tar.TarArchiveOutputStream(gzip)) {
            byte[] content = "echo agent".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            org.apache.commons.compress.archivers.tar.TarArchiveEntry entry =
                    new org.apache.commons.compress.archivers.tar.TarArchiveEntry("agent");
            entry.setSize(content.length);
            entry.setMode(0100755);
            tar.putArchiveEntry(entry);
            tar.write(content);
            tar.closeArchiveEntry();
            tar.finish();
        }
        byte[] archiveBytes = tarBytes.toByteArray();
        String sha256 = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(archiveBytes));

        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress(0), 0);
        try {
            server.createContext("/agent.tar.gz", exchange -> {
                exchange.getResponseHeaders().add("Location", "/final.tar.gz");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
            });
            server.createContext("/final.tar.gz", exchange -> {
                exchange.sendResponseHeaders(200, archiveBytes.length);
                exchange.getResponseBody().write(archiveBytes);
                exchange.close();
            });
            server.start();
            int port = server.getAddress().getPort();
            String entryJson = "{\"agents\":[{\"id\":\"redirect-agent\",\"name\":\"Redirect Agent\",\"version\":\"1.0\","
                    + "\"distribution\":{\"binary\":{\"" + AcpAgentInstaller.currentPlatformKey() + "\":"
                    + "{\"archive\":\"http://localhost:" + port + "/agent.tar.gz\",\"cmd\":\"agent\",\"sha256\":\"" + sha256 + "\"}}}}]}";
            var entry = AcpAgentCatalog.parse(entryJson).get(0);

            Path command = AcpAgentInstaller.install(entry, userDir, null);
            assertTrue(Files.isRegularFile(command));
            assertEquals("agent", command.getFileName().toString());
        } finally {
            server.stop(0);
        }
    }
}
