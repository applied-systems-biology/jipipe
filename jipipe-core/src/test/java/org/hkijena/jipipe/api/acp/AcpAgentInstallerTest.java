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
}
