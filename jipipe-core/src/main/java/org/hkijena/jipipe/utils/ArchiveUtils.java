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

import org.apache.commons.compress.archivers.ArchiveEntry;
import org.apache.commons.compress.archivers.ArchiveException;
import org.apache.commons.compress.archivers.ArchiveInputStream;
import org.apache.commons.compress.archivers.ArchiveStreamFactory;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.hkijena.jipipe.api.JIPipeProgressInfo;

import java.io.*;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class ArchiveUtils {

    private static final int BUFFER_SIZE = 8192;

    public static void compressFileOrDirectoryToZip(Path fileToZip, Path zipFile, JIPipeProgressInfo progressInfo) throws IOException {
        try (ZipOutputStream zipOut = new ZipOutputStream(new FileOutputStream(zipFile.toFile()))) {
            compressFileToZip(fileToZip, fileToZip.getFileName().toString(), zipOut, progressInfo);
        }
    }

    public static void compressDirectoryToZip(Path rootPath, String rootPathName, Path zipFile, JIPipeProgressInfo progressInfo) throws IOException {
        if (!Files.isDirectory(rootPath)) {
            throw new IOException("Path is not a directory");
        }
        try (ZipOutputStream zipOut = new ZipOutputStream(new FileOutputStream(zipFile.toFile()))) {
            compressFileToZip(rootPath, rootPathName, zipOut, progressInfo);
        }
    }

    private static void compressFileToZip(Path fileToZip, String fileName, ZipOutputStream zipOut, JIPipeProgressInfo progressInfo) throws IOException {
        if (Files.isHidden(fileToZip)) {
            return;
        }
        if (Files.isDirectory(fileToZip)) {
            if (fileName.endsWith("/")) {
                zipOut.putNextEntry(new ZipEntry(fileName));
                zipOut.closeEntry();
            } else {
                zipOut.putNextEntry(new ZipEntry(fileName + "/"));
                zipOut.closeEntry();
            }
            List<Path> children = Files.list(fileToZip).collect(Collectors.toList());
            for (Path childFile : children) {
                compressFileToZip(childFile, fileName + "/" + childFile.getFileName(), zipOut, progressInfo);
            }
            return;
        }
        progressInfo.log("ZIP " + fileToZip + " -> " + fileName);
        try (FileInputStream fis = new FileInputStream(fileToZip.toFile())) {
            ZipEntry zipEntry = new ZipEntry(fileName);
            zipOut.putNextEntry(zipEntry);
            byte[] bytes = new byte[BUFFER_SIZE];
            int length;
            while ((length = fis.read(bytes)) >= 0) {
                zipOut.write(bytes, 0, length);
            }
        }
    }

    /**
     * Unzips a file
     *
     * @param zipFile      the zip file
     * @param targetDir    the target dir
     * @param progressInfo the progress info
     * @throws IOException io exception
     */
    public static void decompressZipFile(Path zipFile, Path targetDir, JIPipeProgressInfo progressInfo) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        try (ZipFile zip = new ZipFile(zipFile.toFile())) {
            Enumeration<ZipArchiveEntry> entries = zip.getEntriesInPhysicalOrder();
            while (entries.hasMoreElements()) {
                ZipArchiveEntry zipEntry = entries.nextElement();
                if (zipEntry.isDirectory()) {
                    Path newDirectory = decompressZipFileNewFile(targetDir, zipEntry);
                    progressInfo.log(newDirectory.toString());
                    if (!Files.isDirectory(newDirectory))
                        Files.createDirectories(newDirectory);
                    applyZipEntryPermissions(zipEntry, newDirectory, progressInfo);
                } else {
                    Path newFile = decompressZipFileNewFile(targetDir, zipEntry);
                    progressInfo.log(newFile.toString());
                    if (!Files.isDirectory(newFile.getParent()))
                        Files.createDirectories(newFile.getParent());
                    if (Files.exists(newFile)) {
                        Files.delete(newFile);
                    }
                    try (InputStream fis = zip.getInputStream(zipEntry);
                         FileOutputStream fos = new FileOutputStream(newFile.toFile())) {
                        int len;
                        while ((len = fis.read(buffer)) > 0) {
                            fos.write(buffer, 0, len);
                        }
                    }
                    applyZipEntryPermissions(zipEntry, newFile, progressInfo);
                }
            }
        }
    }

    private static Path decompressZipFileNewFile(Path destinationDir, ZipArchiveEntry zipEntry) throws IOException {
        Path destFile = destinationDir.resolve(zipEntry.getName());

        String destDirPath = destinationDir.toFile().getCanonicalPath();
        String destFilePath = destFile.toFile().getCanonicalPath();

        if (!destFilePath.startsWith(destDirPath + File.separator)) {
            throw new IOException("Entry is outside of the target dir: " + zipEntry.getName());
        }

        return destFile;
    }

    private static boolean posixPermissionViewsSupported() {
        return FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
    }

    /**
     * Best-effort: restores the Unix mode bits of a zip entry (stored in the entry's external file
     * attributes) on the extracted path. Entries without a mode (0) keep their default permissions.
     * Never fails the extraction: skipped with a debug log on filesystems without POSIX support or
     * when the mode cannot be applied.
     *
     * @param zipEntry     the entry whose Unix mode to apply
     * @param extractedPath the extracted file or directory
     * @param progressInfo  the progress info
     */
    private static void applyZipEntryPermissions(ZipArchiveEntry zipEntry, Path extractedPath, JIPipeProgressInfo progressInfo) {
        int mode = zipEntry.getUnixMode() & 07777;
        if (mode == 0) {
            return;
        }
        if (!posixPermissionViewsSupported()) {
            progressInfo.debug("Skipping Unix mode " + Integer.toOctalString(mode) + " for " + extractedPath
                    + ": POSIX file attribute views are not supported");
            return;
        }
        try {
            Files.setPosixFilePermissions(extractedPath, posixPermissionsFromMode(mode));
        } catch (UnsupportedOperationException ignored) {
            // Filesystem without POSIX support: best-effort, never fail the extraction
            progressInfo.debug("Skipping Unix mode " + Integer.toOctalString(mode) + " for " + extractedPath
                    + ": filesystem does not support POSIX permissions");
        } catch (IOException io) {
            progressInfo.debug("Failed to apply Unix mode " + Integer.toOctalString(mode) + " to " + extractedPath
                    + ": " + io.getMessage());
        }
    }

    private static Set<PosixFilePermission> posixPermissionsFromMode(int mode) {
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

    public static void decompressTarGZ(Path tarGzFile, Path targetDir, JIPipeProgressInfo progressInfo) throws IOException {
        TarGzExtractor.decompressTarGZ(tarGzFile, targetDir, progressInfo);
    }

    /**
     * Returns the contents of the specified entry inside an archive (ZIP or tar.gz)
     * as a byte array, or null if the entry is not found.
     *
     * @param archivePath  the path to the archive file
     * @param internalPath the path to the entry within the archive
     * @return the entry’s data as a byte array, or null if not found
     * @throws IOException if there is an error reading or processing the archive
     */
    public static byte[] decompressArchiveEntry(Path archivePath, Path internalPath) throws IOException {
        // Normalize the entry name to use forward slashes (as is common in archives)
        String targetEntryName = internalPath.toString().replace('\\', '/');
        // Get the archive file name in lower-case for extension checking
        String fileName = archivePath.getFileName().toString().toLowerCase(Locale.ROOT);

        try (InputStream fis = Files.newInputStream(archivePath);
             BufferedInputStream bis = new BufferedInputStream(fis)) {

            // Wrap the stream in a Gzip decompressor if the file is a tar.gz (or .tgz)
            InputStream decompressedStream = (fileName.endsWith(".tar.gz") || fileName.endsWith(".tgz"))
                    ? new GzipCompressorInputStream(bis)
                    : bis;

            // Create the archive stream (auto-detects the archive type, e.g. ZIP or TAR)
            try (ArchiveInputStream archiveInputStream =
                         new ArchiveStreamFactory().createArchiveInputStream(decompressedStream)) {

                ArchiveEntry entry;
                // Loop through all entries in the archive
                while ((entry = archiveInputStream.getNextEntry()) != null) {
                    // Compare the entry's name with the target name
                    if (entry.getName().equals(targetEntryName)) {
                        // Read the contents of the found entry into a byte array
                        ByteArrayOutputStream baos = new ByteArrayOutputStream();
                        byte[] buffer = new byte[8192];
                        int n;
                        while ((n = archiveInputStream.read(buffer)) != -1) {
                            baos.write(buffer, 0, n);
                        }
                        return baos.toByteArray();
                    }
                }
            }
        } catch (ArchiveException e) {
            throw new IOException("Error processing archive " + archivePath, e);
        }

        // Return null if the entry was not found
        return null;
    }

    /**
     * Checks whether the given file appears to be a ZIP archive by inspecting its magic bytes.
     *
     * @param path the path to the file
     * @return true if the file starts with one of the ZIP magic signatures, false otherwise
     */
    public static boolean isZipFile(Path path) {
        if (Files.notExists(path) || Files.isDirectory(path)) {
            return false;
        }

        byte[] signature = new byte[4];
        try (InputStream is = Files.newInputStream(path)) {
            if (is.read(signature) != 4) {
                return false;
            }
        } catch (IOException ignored) {
            return false;
        }

        return isZipSignature(signature);
    }

    private static boolean isZipSignature(byte[] sig) {
        return (sig[0] == 0x50 && sig[1] == 0x4B && (
                (sig[2] == 0x03 && sig[3] == 0x04) ||  // regular
                        (sig[2] == 0x05 && sig[3] == 0x06) ||  // empty
                        (sig[2] == 0x07 && sig[3] == 0x08)     // spanned
        ));
    }

    public static void main(String[] args) throws IOException {
        JIPipeProgressInfo progressInfo = new JIPipeProgressInfo();
        progressInfo.setLogToStdOut(true);
        Path tarFile = Paths.get("/data/JIPipe/dist-omnipose/easy-python3.8-omnipose0.2.1-cpu-linux-ubuntu22.04.tar.gz");
        Path outputDir = Paths.get("/home/rgerst/tmp/python/");
        decompressTarGZ(tarFile, outputDir, progressInfo);
        Files.list(outputDir.resolve("python").resolve("bin")).forEach(PathUtils::makeUnixExecutable);
    }
}
