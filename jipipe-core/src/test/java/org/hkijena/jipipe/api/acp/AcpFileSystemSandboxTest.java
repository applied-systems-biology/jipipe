package org.hkijena.jipipe.api.acp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class AcpFileSystemSandboxTest {

    @Test
    void rejectsDotDotAndSymlinkEscapes(@TempDir Path root, @TempDir Path outside) throws Exception {
        Path secret = outside.resolve("secret.txt");
        Files.writeString(secret, "secret");
        AcpFileSystemSandbox box = new AcpFileSystemSandbox(root, java.util.List.of());
        assertFalse(box.isAllowed(secret));
        assertFalse(box.isAllowed(root.resolve("..").resolve(outside.getFileName()).resolve("secret.txt")));
        Path link = root.resolve("link");
        try { Files.createSymbolicLink(link, outside); } catch (UnsupportedOperationException | java.io.IOException e) { return; }
        assertFalse(box.isAllowed(link.resolve("secret.txt")));
    }

    @Test
    void allowsFilesBelowCwd(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("a.txt"), "line1\nline2\nline3");
        AcpFileSystemSandbox box = new AcpFileSystemSandbox(root, java.util.List.of());
        assertEquals("line2\n", box.read(root.resolve("a.txt"), 2, 1));
    }

    @Test
    void writeRoundTripsAndTruncates(@TempDir Path root) throws Exception {
        AcpFileSystemSandbox box = new AcpFileSystemSandbox(root, java.util.List.of());
        Path file = root.resolve("out.txt");
        box.write(file, "first\nsecond");
        assertEquals("first\nsecond", Files.readString(file));
        box.write(file, "replaced");
        assertEquals("replaced", Files.readString(file));
    }

    @Test
    void writeOutsideTheRootSetViolates(@TempDir Path root, @TempDir Path outside) throws Exception {
        AcpFileSystemSandbox box = new AcpFileSystemSandbox(root, java.util.List.of());
        Path target = outside.resolve("evil.txt");
        SandboxViolationException e = assertThrows(SandboxViolationException.class,
                () -> box.write(target, "nope"));
        assertEquals(-32602, e.getCode());
        assertFalse(Files.exists(target));
        // The same target spelled with a dot-dot segment is refused as well.
        assertThrows(SandboxViolationException.class,
                () -> box.write(root.resolve("..").resolve(outside.getFileName()).resolve("evil.txt"), "nope"));
    }

    @Test
    void readOutsideTheRootSetViolates(@TempDir Path root, @TempDir Path outside) {
        AcpFileSystemSandbox box = new AcpFileSystemSandbox(root, java.util.List.of());
        SandboxViolationException e = assertThrows(SandboxViolationException.class,
                () -> box.read(outside.resolve("secret.txt"), null, null));
        assertEquals(-32602, e.getCode());
    }

    @Test
    void additionalDirectoriesExtendTheRootSet(@TempDir Path root, @TempDir Path extra) throws Exception {
        Files.writeString(extra.resolve("b.txt"), "x");
        AcpFileSystemSandbox box = new AcpFileSystemSandbox(root, java.util.List.of(extra));
        assertTrue(box.isAllowed(extra.resolve("b.txt")));
        assertEquals("x\n", box.read(extra.resolve("b.txt"), null, null));
    }

    @Test
    void stringVariantToleratesMissingTargetWherePathVariantRefuses(@TempDir Path root) {
        AcpFileSystemSandbox box = new AcpFileSystemSandbox(root, java.util.List.of());
        Path missing = root.resolve("not-yet.txt");
        // The write-tolerant String variant (the session guard predicate) accepts a
        // not-yet-existing target inside a root; the Path variant requires existence.
        assertTrue(box.isAllowed(missing.toString()));
        assertFalse(box.isAllowed(missing));
        // The same missing target spelled outside any root is refused by both.
        assertFalse(box.isAllowed(root.resolve("..").resolve("elsewhere.txt").toString()));
    }
}
