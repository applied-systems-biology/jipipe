package org.hkijena.jipipe.api.acp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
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
    void downloadFollowsRedirects(@TempDir Path userDir) throws Exception {
        // A tiny tar.gz with a single "agent" file at the archive root.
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
