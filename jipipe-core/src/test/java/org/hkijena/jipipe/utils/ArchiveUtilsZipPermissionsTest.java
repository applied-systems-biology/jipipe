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

package org.hkijena.jipipe.utils;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.Set;

import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the Unix permission handling of {@link ArchiveUtils#decompressZipFile(Path, Path, JIPipeProgressInfo)}:
 * the mode bits stored in a zip entry (its central directory external attributes) must be restored on
 * POSIX filesystems, and applying those permissions must never fail the extraction itself.
 * <p>
 * Test zips are built with commons-compress {@link ZipArchiveOutputStream}/{@link ZipArchiveEntry#setUnixMode(int)},
 * which is the same writer family as real-world zip artifacts; the Unix mode lives in the central directory,
 * so only a random-access read of the archive (not a local-header streaming read) can see it.
 * <p>
 * POSIX-dependent assertions are skipped (via assumptions) on filesystems without POSIX support.
 */
class ArchiveUtilsZipPermissionsTest {

    @TempDir
    Path tempDir;

    private final JIPipeProgressInfo progressInfo = new JIPipeProgressInfo();

    /**
     * A spec for one zip entry: name, content bytes, and Unix mode (0 = no mode stored).
     */
    private record ZipEntrySpec(String name, byte[] content, int mode) {
        static ZipEntrySpec file(String name, byte[] content, int mode) {
            return new ZipEntrySpec(name, content, mode);
        }

        static ZipEntrySpec directory(String name, int mode) {
            return new ZipEntrySpec(name.endsWith("/") ? name : name + "/", new byte[0], mode);
        }
    }

    private static boolean posixSupported() {
        return FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
    }

    private static Set<PosixFilePermission> posixPermissions(int mode) {
        Set<PosixFilePermission> perms = EnumSet.noneOf(PosixFilePermission.class);
        if ((mode & 0400) != 0) perms.add(PosixFilePermission.OWNER_READ);
        if ((mode & 0200) != 0) perms.add(PosixFilePermission.OWNER_WRITE);
        if ((mode & 0100) != 0) perms.add(PosixFilePermission.OWNER_EXECUTE);
        if ((mode & 0040) != 0) perms.add(PosixFilePermission.GROUP_READ);
        if ((mode & 0020) != 0) perms.add(PosixFilePermission.GROUP_WRITE);
        if ((mode & 0010) != 0) perms.add(PosixFilePermission.GROUP_EXECUTE);
        if ((mode & 0004) != 0) perms.add(PosixFilePermission.OTHERS_READ);
        if ((mode & 0002) != 0) perms.add(PosixFilePermission.OTHERS_WRITE);
        if ((mode & 0001) != 0) perms.add(PosixFilePermission.OTHERS_EXECUTE);
        return perms;
    }

    private void writeZip(Path zipFile, ZipEntrySpec... specs) throws IOException {
        try (ZipArchiveOutputStream out = new ZipArchiveOutputStream(Files.newOutputStream(zipFile))) {
            for (ZipEntrySpec spec : specs) {
                ZipArchiveEntry entry = new ZipArchiveEntry(spec.name());
                if (spec.mode() != 0) {
                    entry.setUnixMode(spec.mode());
                }
                out.putArchiveEntry(entry);
                out.write(spec.content());
                out.closeArchiveEntry();
            }
        }
    }

    @Test
    void zipEntryExecBitIsRestored() throws IOException {
        assumeTrue(posixSupported(), "POSIX file attribute view not supported on this filesystem");
        Path zipFile = tempDir.resolve("perms.zip");
        writeZip(zipFile,
                ZipEntrySpec.file("tool.sh", "#!/bin/sh\necho hi\n".getBytes(), 0100755),
                ZipEntrySpec.file("data.txt", "world".getBytes(), 0100644));

        Path out = tempDir.resolve("out-exec");
        ArchiveUtils.decompressZipFile(zipFile, out, progressInfo);

        Set<PosixFilePermission> execPerms = Files.getPosixFilePermissions(out.resolve("tool.sh"));
        assertTrue(execPerms.contains(PosixFilePermission.OWNER_EXECUTE),
                "0755 entry must keep owner-execute, got " + execPerms);
        assertTrue(execPerms.contains(PosixFilePermission.GROUP_EXECUTE),
                "0755 entry must keep group-execute, got " + execPerms);
        assertTrue(execPerms.contains(PosixFilePermission.OTHERS_EXECUTE),
                "0755 entry must keep others-execute, got " + execPerms);

        Set<PosixFilePermission> dataPerms = Files.getPosixFilePermissions(out.resolve("data.txt"));
        for (PosixFilePermission perm : dataPerms) {
            assertFalse(perm.name().endsWith("EXECUTE"),
                    "0644 entry must carry no execute bit, got " + dataPerms);
        }
    }

    @Test
    void directoryEntryGetsRwxrXrX() throws IOException {
        assumeTrue(posixSupported(), "POSIX file attribute view not supported on this filesystem");
        Path zipFile = tempDir.resolve("dir.zip");
        writeZip(zipFile,
                ZipEntrySpec.directory("sub", 040755),
                ZipEntrySpec.file("sub/inner.txt", "x".getBytes(), 0));

        Path out = tempDir.resolve("out-dir");
        ArchiveUtils.decompressZipFile(zipFile, out, progressInfo);

        Path dir = out.resolve("sub");
        assertTrue(Files.isDirectory(dir), "directory entry must extract as a directory");
        Set<PosixFilePermission> dirPerms = Files.getPosixFilePermissions(dir);
        // 040755 -> 0755 = rwxr-xr-x
        assertEquals(posixPermissions(0755), dirPerms,
                "0755 directory entry must extract with rwxr-xr-x, got " + dirPerms);
    }

    @Test
    void extractionWithoutUnixModeSucceeds() throws IOException {
        assumeTrue(posixSupported(), "POSIX file attribute view not supported on this filesystem");
        Path zipFile = tempDir.resolve("nomode.zip");
        writeZip(zipFile,
                ZipEntrySpec.file("plain.txt", "content".getBytes(), 0));

        Path out = tempDir.resolve("out-nomode");
        assertDoesNotThrow(() -> ArchiveUtils.decompressZipFile(zipFile, out, progressInfo));
        assertTrue(Files.isRegularFile(out.resolve("plain.txt")), "entry without unix mode must still extract");
        assertEquals("content", Files.readString(out.resolve("plain.txt")));
        // Default permissions: no execute bits (guards the mode == 0 skip)
        Set<PosixFilePermission> perms = Files.getPosixFilePermissions(out.resolve("plain.txt"));
        for (PosixFilePermission perm : perms) {
            assertFalse(perm.name().endsWith("EXECUTE"),
                    "entry without unix mode must keep default (non-executable) permissions, got " + perms);
        }
    }

    @Test
    void corruptOrNonZipInputFailsClean() throws IOException {
        Path notZip = tempDir.resolve("not-a-zip.txt");
        Files.writeString(notZip, "this is definitely not a zip archive");
        Path out = tempDir.resolve("out-corrupt");

        // Contract: a non-zip input fails clean with an IOException (the archive cannot be opened),
        // rather than silently extracting nothing or throwing some unrelated runtime error.
        assertThrows(IOException.class,
                () -> ArchiveUtils.decompressZipFile(notZip, out, progressInfo));
    }
}
