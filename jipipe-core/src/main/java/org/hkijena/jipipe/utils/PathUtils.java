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

import ij.IJ;
import ij.Prefs;
import org.apache.commons.lang3.SystemUtils;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeApplicationIdentity;
import org.hkijena.jipipe.api.JIPipeBuildInfo;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.desktop.commons.dialogs.Button;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.slf4j.LoggerFactory;

import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Utilities for handling paths
 */
public class PathUtils {

    /**
     * The name of the marker file inside a profile directory that records
     * that the profile carry-over decision was made for it (work item #1443).
     */
    public static final String PROFILE_CARRY_OVER_MARKER = "profile-carry-over.done";

    public static final FileNameExtensionFilter EXTENSION_FILTER_CSV = new FileNameExtensionFilter("CSV table (*.csv)", "csv");
    public static final FileNameExtensionFilter EXTENSION_FILTER_TSV = new FileNameExtensionFilter("TSV table (*.tsv)", "tsv");
    public static final FileNameExtensionFilter EXTENSION_FILTER_XLSX = new FileNameExtensionFilter("Excel table (*.xlsx)", "xlsx");
    public static final FileNameExtensionFilter EXTENSION_FILTER_PNG = new FileNameExtensionFilter("PNG image (*.png)", "png");
    public static final FileNameExtensionFilter EXTENSION_FILTER_IMAGEIO_IMAGES = new FileNameExtensionFilter("Image file (*.png, *.jpg, *.jpeg, *.bmp)", "png", "jpg", "jpeg", "bmp");
    public static final FileNameExtensionFilter EXTENSION_FILTER_SVG = new FileNameExtensionFilter("SVG image (*.svg)", "svg");
    public static final FileNameExtensionFilter EXTENSION_FILTER_MD = new FileNameExtensionFilter("Markdown text (*.md)", "md");
    public static final FileNameExtensionFilter EXTENSION_FILTER_PDF = new FileNameExtensionFilter("Portable document format (*.pdf)", "pdf");
    public static final FileNameExtensionFilter EXTENSION_FILTER_HTML = new FileNameExtensionFilter("HTML document (*.html, *.htm)", "html", "htm");
    public static final FileNameExtensionFilter EXTENSION_FILTER_JPEG = new FileNameExtensionFilter("JPEG image (*.jpg, *.jpeg)", "jpg", "jpeg");
    public static final FileNameExtensionFilter EXTENSION_FILTER_BMP = new FileNameExtensionFilter("Bitmap image (*.bmp)", "bmp");
    public static final FileNameExtensionFilter EXTENSION_FILTER_TIFF = new FileNameExtensionFilter("TIFF image (*.tif, *.tiff)", "tif", "tiff");
    public static final FileNameExtensionFilter EXTENSION_FILTER_OME_TIFF = new FileNameExtensionFilter("OME TIFF image (*.ome.tif, *.ome.tiff)", "ome.tif", "ome.tiff");
    public static final FileNameExtensionFilter EXTENSION_FILTER_JIP_JIPX = new FileNameExtensionFilter("JIPipe project (*.jip, *.jipx)", "jipx", "jip");
    public static final FileNameExtensionFilter EXTENSION_FILTER_JIP = new FileNameExtensionFilter("Legacy JIPipe project (*.jip)", "jip");
    public static final FileNameExtensionFilter EXTENSION_FILTER_JIPX = new FileNameExtensionFilter("JIPipe project crate (*.jipx)", "jipx");
    public static final FileNameExtensionFilter EXTENSION_FILTER_JIPE = new FileNameExtensionFilter("JIPipe extension (*.jipe)", "jipe");
    public static final FileNameExtensionFilter EXTENSION_FILTER_JIPC = new FileNameExtensionFilter("JIPipe compartment (*.jipc)", "jipc");
    public static final FileNameExtensionFilter EXTENSION_FILTER_JSON = new FileNameExtensionFilter("JSON file (*.json)", "json");
    public static final FileNameExtensionFilter EXTENSION_FILTER_NDJSON = new FileNameExtensionFilter("NDJSON data file (*.ndjson)", "ndjson");
    public static final FileNameExtensionFilter EXTENSION_FILTER_TXT = new FileNameExtensionFilter("Text file (*.txt)", "txt", "log");
    public static final FileNameExtensionFilter EXTENSION_FILTER_ZIP = new FileNameExtensionFilter("ZIP file (*.zip)", "zip");
    public static final FileNameExtensionFilter EXTENSION_FILTER_TAR_GZ = new FileNameExtensionFilter("GZipped TAR file (*.tar.gz)", "tar.gz");
    public static final FileNameExtensionFilter EXTENSION_FILTER_ARCHIVE = new FileNameExtensionFilter("Archive (*.zip, *.tar.gz)", "zip", "gz");
    public static final FileNameExtensionFilter EXTENSION_FILTER_ROI_ZIP = new FileNameExtensionFilter("ImageJ ROIs (*.zip)", "zip");
    public static final FileNameExtensionFilter EXTENSION_FILTER_ROI = new FileNameExtensionFilter("ImageJ ROI (*.roi)", "roi");
    public static final FileNameExtensionFilter EXTENSION_FILTER_ROIS = new FileNameExtensionFilter("ImageJ ROI (*.roi, *.zip)", "roi", "zip");
    public static final FileNameExtensionFilter EXTENSION_FILTER_WORKFLOW_RO_CRATE = new FileNameExtensionFilter("Workflow RO-Crate (*.crate.zip)", "crate.zip");
    public static final FileNameExtensionFilter EXTENSION_FILTER_AVI = new FileNameExtensionFilter("Video file (*.avi)", "avi");
    public static final FileNameExtensionFilter EXTENSION_FILTER_HDF5 = new FileNameExtensionFilter("HDF5 data (*.hdf5, *.h5)", "hdf5", "h5");
    public static final FileNameExtensionFilter EXTENSION_FILTER_ZARR_ZIP = new FileNameExtensionFilter("ZARR ZIP (*.zarr.zip)", "zarr.zip");
    public static final String RANDOM_TMP_CHARACTERS = "abcdefghijklmnopqrstuvwxyz0123456789";
    public static final int RANDOM_TMP_LENGTH = 7;

    private PathUtils() {

    }

    /**
     * Makes a file/directory executable
     * Does nothing if the OS is Windows
     *
     * @param path the path
     */
    public static void makeUnixExecutable(Path path) {
        if (SystemUtils.IS_OS_WINDOWS)
            return;
        try {
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path);
            permissions.add(PosixFilePermission.OWNER_EXECUTE);
            permissions.add(PosixFilePermission.GROUP_EXECUTE);
            permissions.add(PosixFilePermission.OTHERS_EXECUTE);
            Files.setPosixFilePermissions(path, permissions);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }


    public static Path resolveAndMakeSubDirectory(Path directory, String name) {
        return resolveAndMakeSubDirectory(directory, Paths.get(name));
    }

    public static Path resolveAndMakeSubDirectory(Path directory, Path name) {
        Path result = directory.resolve(name);
        if (!Files.exists(result)) {
            try {
                Files.createDirectories(result);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
        return result;
    }

    public static void copyDirectory(Path sourcePath, Path targetPath, JIPipeProgressInfo progressInfo) {
        // Copy the directory with progress logging
        try {
            Files.walkFileTree(sourcePath, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    // Create the corresponding destination directory
                    Path relativePath = sourcePath.relativize(dir);
                    Path destinationDir = targetPath.resolve(relativePath);
                    Files.createDirectories(destinationDir);

                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    // Copy the file with attributes
                    Path relativePath = sourcePath.relativize(file);
                    Path destinationFile = targetPath.resolve(relativePath);

                    progressInfo.log(file + " --> " + destinationFile);
                    Files.copy(file, destinationFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);

                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {

                    progressInfo.log("ERROR: Unable to process " + file);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public static void copyDirectory(Path sourcePath, Path targetPath, Predicate<Path> directoryFilter, JIPipeProgressInfo progressInfo) {
        // Copy the directory with progress logging
        try {
            Files.walkFileTree(sourcePath, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    if (directoryFilter.test(dir)) {

                        // Create the corresponding destination directory
                        Path relativePath = sourcePath.relativize(dir);
                        Path destinationDir = targetPath.resolve(relativePath);
                        Files.createDirectories(destinationDir);

                        return FileVisitResult.CONTINUE;
                    } else {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    // Copy the file with attributes
                    Path relativePath = sourcePath.relativize(file);
                    Path destinationFile = targetPath.resolve(relativePath);

                    progressInfo.log(file + " --> " + destinationFile);
                    Files.copy(file, destinationFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);

                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {

                    progressInfo.log("ERROR: Unable to process " + file);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public static void deleteDirectoryRecursively(Path path, JIPipeProgressInfo progressInfo) {
        FileVisitor<Path> visitor = new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                progressInfo.log("Delete: " + file.toString());
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {
                progressInfo.log("Delete: " + file.toString());
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                if (exc != null) {
                    throw exc;
                }
                progressInfo.log("Delete: " + dir.toString());
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        };
        try {
            Files.walkFileTree(path, visitor);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public static List<Path> listDirectory(Path directory) throws IOException {
        List<Path> result = new ArrayList<>();
        try (Stream<Path> stream = Files.list(directory)) {
            stream.forEach(result::add);
        }
        return result;
    }

    public static void copyOrLink(Path source, Path target, JIPipeProgressInfo progressInfo) {
        if (SystemUtils.IS_OS_WINDOWS) {
            // Copy file
            progressInfo.log("Copy " + source + " to " + target);
            try {
                Files.copy(source, target);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        } else {
            // Create symlink
            progressInfo.log("Link " + source + " to " + target);
            try {
                Files.createSymbolicLink(target, source);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
    }

    /**
     * Finds a file in the specified folder with given extension
     *
     * @param folder     the path
     * @param extensions Should contain the dot
     * @return null if no file was found
     */
    public static Path findFileByExtensionIn(Path folder, String... extensions) {
        try (Stream<Path> stream = Files.list(folder)) {
            return stream.filter(p -> Files.isRegularFile(p) && Arrays.stream(extensions).anyMatch(e -> p.toString().endsWith(e))).findFirst().orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Finds a file in the specified folder with given extension
     *
     * @param folder     the path
     * @param extensions Should contain the dot
     * @return null if no file was found
     */
    public static Path findFileByExtensionRecursivelyIn(Path folder, String... extensions) {
        try (Stream<Path> stream = Files.walk(folder)) {
            return stream.filter(p -> Files.isRegularFile(p) && Arrays.stream(extensions).anyMatch(e -> p.toString().endsWith(e))).findFirst().orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Finds a file in the specified folder with given extension
     *
     * @param folder     the path
     * @param extensions Should contain the dot
     * @return null if no file was found
     */
    public static List<Path> findFilesByExtensionIn(Path folder, String... extensions) {
        try (Stream<Path> stream = Files.list(folder)) {
            return stream.filter(p -> Files.isRegularFile(p) && (extensions.length == 0 || Arrays.stream(extensions).anyMatch(e -> p.toString().endsWith(e)))).collect(Collectors.toList());
        } catch (IOException e) {
            return new ArrayList<>();
        }
    }

    /**
     * Finds a file in the specified folder with given extension
     *
     * @param folder the path
     * @return null if no file was found
     */
    public static List<Path> listSubDirectories(Path folder) {
        try (Stream<Path> stream = Files.list(folder)) {
            return stream.filter(Files::isDirectory).collect(Collectors.toList());
        } catch (IOException e) {
            return new ArrayList<>();
        }
    }

    /**
     * Converts UNIX paths to Windows and Windows paths to UNIX
     *
     * @param paths the paths. This list must be modifiable
     */
    public static void normalizeList(List<Path> paths) {
        for (int i = 0; i < paths.size(); i++) {
            try {
                if (SystemUtils.IS_OS_WINDOWS) {
                    paths.set(i, Paths.get(StringUtils.nullToEmpty(paths.get(i)).replace('/', '\\')));
                } else {
                    paths.set(i, Paths.get(StringUtils.nullToEmpty(paths.get(i)).replace('\\', '/')));
                }
            } catch (Exception e) {
                paths.set(i, Paths.get(""));
            }
        }
    }

    public static Path normalize(Path path) {
        try {
            if (SystemUtils.IS_OS_WINDOWS) {
                return Paths.get(StringUtils.nullToEmpty(path).replace('/', '\\'));
            } else {
                return Paths.get(StringUtils.nullToEmpty(path).replace('\\', '/'));
            }
        } catch (Exception e) {
            return Paths.get("");
        }
    }

    /**
     * Returns the first path that exists
     *
     * @param paths paths
     * @return first path that exists or null
     */
    public static Path findAnyOf(Path... paths) {
        for (Path path : paths) {
            if (Files.exists(path)) {
                return path;
            }
        }
        return null;
    }

    /**
     * Gets the legacy user directory.
     * This will be automatically moved to the correct user directory if needed
     *
     * @return the legacy user directory
     */
    public static Path getLegacyJIPipeUserDir() {
        Path result = PathUtils.getImageJDir().resolve("jipipe");
        try {
            Files.createDirectories(result);
        } catch (IOException e) {
            IJ.handleException(e);
        }
        return result;
    }

    /**
     * Returns the directory that contains unspecified shared data
     *
     * @return the base directory
     */
    public static Path getJIPipeSharedDir() {
        if (System.getenv().containsKey("JIPIPE_OVERRIDE_SHARED_DIR")) {
            return Paths.get(System.getenv().get("JIPIPE_OVERRIDE_SHARED_DIR"));
        }
        if (JIPipe.getInstance() != null && JIPipe.getInstance().getInitializationSettings().getOverrideSharedDir() != null) {
            return JIPipe.getInstance().getInitializationSettings().getOverrideSharedDir();
        }
        if (SystemUtils.IS_OS_WINDOWS) {
            return Paths.get(System.getenv("APPDATA")).resolve("JIPipe")
                    .resolve("shared");
        } else if (SystemUtils.IS_OS_LINUX) {
            if (System.getenv().containsKey("XDG_DATA_HOME") && !StringUtils.isNullOrEmpty(System.getProperty("XDG_DATA_HOME"))) {
                return Paths.get(System.getProperty("XDG_DATA_HOME"))
                        .resolve("JIPipe")
                        .resolve("shared");
            } else {
                return getHomeDirectory().resolve(".local")
                        .resolve("share").resolve("JIPipe")
                        .resolve("shared");
            }
        } else if (SystemUtils.IS_OS_MAC_OSX) {
            return getHomeDirectory().resolve("Library").resolve("Application Support")
                    .resolve("JIPipe").resolve("shared");
        } else {
            return getLegacyJIPipeUserDir().resolve("shared");
        }
    }

    /**
     * Returns the base directory that contains all profiles
     * <p>
     * The base can be overridden for the current process, in this order:
     * <ol>
     * <li>the environment variable {@code JIPIPE_OVERRIDE_USER_DIR_BASE} (as
     * documented in the CLI help),</li>
     * <li>the initialization settings ({@code JIPipeServiceInitializationSettings#setOverrideUserDirBase},
     * used by the CLI's {@code --profile-dir} and by tests that redirect the
     * profile after boot),</li>
     * <li>the system property {@code jipipe.override.user.dir.base}. Unlike the
     * environment variable, a system property can be set at runtime, which is
     * what the test suites' {@code LauncherSessionListener}s do: every test
     * JVM points its profile base at a temporary directory, so tests that boot
     * the real JIPipe service never read or write the developer's profile
     * (work item #1356).</li>
     * </ol>
     *
     * @return the base directory
     */
    public static Path getJIPipeUserDirBase() {
        if (System.getenv().containsKey("JIPIPE_OVERRIDE_USER_DIR_BASE")) {
            return Paths.get(System.getenv().get("JIPIPE_OVERRIDE_USER_DIR_BASE"));
        }
        if (JIPipe.getInstance() != null && JIPipe.getInstance().getInitializationSettings().getOverrideUserDirBase() != null) {
            return JIPipe.getInstance().getInitializationSettings().getOverrideUserDirBase();
        }
        String overrideProperty = System.getProperty("jipipe.override.user.dir.base");
        if (!StringUtils.isNullOrEmpty(overrideProperty)) {
            return Paths.get(overrideProperty);
        }
        if (SystemUtils.IS_OS_WINDOWS) {
            return Paths.get(System.getenv("APPDATA")).resolve("JIPipe")
                    .resolve("profiles");
        } else if (SystemUtils.IS_OS_LINUX) {
            if (System.getenv().containsKey("XDG_DATA_HOME") && !StringUtils.isNullOrEmpty(System.getProperty("XDG_DATA_HOME"))) {
                return Paths.get(System.getProperty("XDG_DATA_HOME"))
                        .resolve("JIPipe")
                        .resolve("profiles");
            } else {
                return getHomeDirectory().resolve(".local")
                        .resolve("share").resolve("JIPipe")
                        .resolve("profiles");
            }
        } else if (SystemUtils.IS_OS_MAC_OSX) {
            return getHomeDirectory().resolve("Library").resolve("Application Support")
                    .resolve("JIPipe").resolve("profiles");
        } else {
            return getLegacyJIPipeUserDir().resolve("profiles");
        }
    }

    /**
     * Returns the JIPipe user directory
     *
     * @return the JIPipe user directory
     */
    public static Path getJIPipeUserDir() {
        return getJIPipeUserDir(false);
    }

    /**
     * Initializes the profile of the current build from the profile of a
     * previous build, if needed (work item #1443).
     * <p>
     * The decision is made once per profile and recorded in the
     * {@link #PROFILE_CARRY_OVER_MARKER} marker file: when the marker is
     * present, this method returns immediately. Otherwise a source profile
     * is determined via
     * {@link #findCarryOverSourceProfile(Path, String, String)} and copied
     * into the current profile (excluding the source's {@code backups}
     * directory); when no version-keyed source exists, the legacy profile
     * directory of the 5.x era is used instead - but only when the current
     * profile is still empty, because the legacy directory is a static
     * snapshot of 5.x-era settings that must never overwrite what an
     * earlier build already migrated. The copy is source-wins: a
     * file of the source profile replaces the same-named file of the target,
     * which is what repairs a profile that a broken build already created
     * with default content. The marker is written after the copy (a failed
     * copy leaves no marker, so the next start retries) and replaces any
     * stale marker copied from the source profile.
     * <p>
     * Builds whose profile key is not a version ({@code dev}) carry nothing:
     * their profile is intentionally isolated.
     *
     * @param progressInfo the progress info
     * @return whether a profile was carried over
     */
    public static boolean runProfileCarryOver(JIPipeProgressInfo progressInfo) {
        return runProfileCarryOver(progressInfo, getLegacyJIPipeUserDir());
    }

    /**
     * Same as {@link #runProfileCarryOver(JIPipeProgressInfo)}, with the
     * legacy profile directory injected (testing seam).
     */
    static boolean runProfileCarryOver(JIPipeProgressInfo progressInfo, Path legacyProfileDirectory) {
        Path target = getJIPipeUserDir(false);
        Path markerFile = target.resolve(PROFILE_CARRY_OVER_MARKER);
        if (Files.exists(markerFile)) {
            progressInfo.log("The profile carry-over was already decided for " + target + ". Skipping.");
            return false;
        }
        String profileKey = JIPipeApplicationIdentity.current().getProfileKey();
        String carriedFrom = null;
        if (isNumericVersion(profileKey)) {
            Path source = findCarryOverSourceProfile(getJIPipeUserDirBase(), profileKey, VersionUtils.getJIPipeVersion());
            if (source != null) {
                progressInfo.log("Upgrading from profile " + source);
                Path oldProfileBackupsDirectory = source.resolve("backups");
                copyDirectory(source, target, dir -> !dir.equals(oldProfileBackupsDirectory) && !dir.startsWith(oldProfileBackupsDirectory), progressInfo.resolve("Copy profile"));
                progressInfo.log("Profile upgrade successful. Continuing.");
                carriedFrom = source.getFileName().toString();
            } else {
                // The legacy 5.x profile is only migrated into an empty
                // profile: it is a static snapshot of 5.x-era settings, and
                // an earlier build may already have migrated it into the
                // populated current profile
                boolean targetIsEmpty = !Files.isRegularFile(target.resolve("settings.json"))
                        && listSubDirectories(target).isEmpty();
                if (targetIsEmpty && Files.isDirectory(legacyProfileDirectory)) {

                    // Delete old 3rd party software
                    progressInfo.log("Removing EasyInstaller directories in " + legacyProfileDirectory);
                    for (Path subDirectory : listSubDirectories(legacyProfileDirectory)) {
                        if (subDirectory.getFileName().toString().startsWith("easyinstall-")) {
                            deleteDirectoryRecursively(subDirectory, progressInfo.resolve("Cleanup old 3rd party software"));
                        }
                    }

                    // Copy the profile
                    progressInfo.log("Upgrading from profile " + legacyProfileDirectory);
                    Path oldProfileBackupsDirectory = legacyProfileDirectory.resolve("backups");
                    copyDirectory(legacyProfileDirectory, target, dir -> !dir.equals(oldProfileBackupsDirectory) && !dir.startsWith(oldProfileBackupsDirectory), progressInfo.resolve("Copy profile"));
                    progressInfo.log("Profile upgrade successful. Continuing.");
                    carriedFrom = "legacy";
                }
            }
        } else {
            progressInfo.log("The profile '" + profileKey + "' is not version-keyed. No profile carry-over is applied.");
        }
        writeCarryOverMarker(markerFile, carriedFrom);
        return carriedFrom != null;
    }

    /**
     * Finds the newest profile directory that the current profile may be
     * initialized from (work item #1443).
     * <p>
     * A directory qualifies when all of the following hold:
     * <ul>
     * <li>its name is a plain numeric version,</li>
     * <li>it is not the current profile directory itself,</li>
     * <li>its version is older than the current profile key, <em>or</em> it
     * is a pre-#1372 shared profile: a three-part version with a zero patch
     * component (e.g. {@code 6.0.0}) whose version is not newer than the
     * current build. All builds up to #1372 (including the 6.0.0 snapshots)
     * wrote their settings into that one directory, so it is the
     * predecessor of every stable/volvox profile of the same version line.
     * A published build always has a pipeline IID (at least 1) as its patch
     * component, so zero-patch directories are never a live install of this
     * keying scheme.</li>
     * </ul>
     * Among the qualifying directories the newest version wins; a version
     * tie prefers the shorter (launcher-keyed) name, which is the directory
     * the newer keying scheme wrote into.
     *
     * @param profileBasePath the directory that contains all profiles
     * @param profileKey      the profile key of the current build
     * @param fullVersion     the full version of the current build
     * @return the source profile directory, or null when there is none
     */
    public static Path findCarryOverSourceProfile(Path profileBasePath, String profileKey, String fullVersion) {
        List<String> candidates = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(profileBasePath)) {
            for (Path path : stream) {
                if (!Files.isDirectory(path)) {
                    continue;
                }
                String name = path.getFileName().toString();
                if (isCarryOverSourceName(name, profileKey, fullVersion)) {
                    candidates.add(name);
                }
            }
        } catch (IOException e) {
            return null;
        }
        if (candidates.isEmpty()) {
            return null;
        }
        candidates.sort((first, second) -> {
            int comparison = StringUtils.compareVersions(first, second);
            return comparison != 0 ? comparison : second.compareTo(first);
        });
        return profileBasePath.resolve(candidates.get(candidates.size() - 1));
    }

    /**
     * @param name        the candidate directory name
     * @param profileKey  the profile key of the current build
     * @param fullVersion the full version of the current build
     * @return whether the directory may serve as a carry-over source
     */
    private static boolean isCarryOverSourceName(String name, String profileKey, String fullVersion) {
        if (!isNumericVersion(name) || name.equals(profileKey)) {
            return false;
        }
        if (StringUtils.compareVersions(profileKey, name) > 0) {
            return true;
        }
        // The pre-keying shared profile: a full version whose patch
        // component is zero
        String[] parts = name.split("\\.");
        if (parts.length < 3 || !"0".equals(parts[2])) {
            return false;
        }
        return StringUtils.compareVersions(fullVersion, name) >= 0;
    }

    /**
     * Records the carry-over decision in the marker file. Best-effort: a
     * failed write only means the decision re-runs on the next start (the
     * source-wins copy makes that harmless).
     */
    private static void writeCarryOverMarker(Path markerFile, String carriedFrom) {
        try {
            String content = "carried-from=" + (carriedFrom != null ? carriedFrom : "(none)")
                    + "\nchecked-at=" + DateTimeFormatter.ISO_INSTANT.withZone(ZoneOffset.UTC).format(Instant.now())
                    + "\n";
            Files.writeString(markerFile, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            LoggerFactory.getLogger(PathUtils.class).warn("Could not write the profile carry-over marker {}: {}",
                    markerFile, e);
        }
    }

    /**
     * Returns the JIPipe user directory
     *
     * @return the JIPipe user directory
     */
    public static Path getJIPipeUserDir(boolean allowOldProfile) {
        final Path profileBasePath = PathUtils.getJIPipeUserDirBase();
        // Profile keying by display mode (work item #1372): the launcher
        // modes key on x.y so consecutive builds share one profile, explicit
        // installs key on the full version, dev builds key on 'dev'.
        final String currentVersion = JIPipeApplicationIdentity.current().getProfileKey();
        Path result = profileBasePath.resolve(currentVersion);

        if (allowOldProfile && !Files.isDirectory(result) && Files.isDirectory(profileBasePath)) {
            // Fall back to the newest profile that qualifies as a carry-over
            // source (numeric names only; never a newer-keyed explicit
            // install of the same line, but yes the pre-#1372 shared
            // full-version profiles, e.g. '6.0.0' for '6.0')
            Path previous = findCarryOverSourceProfile(profileBasePath,
                    currentVersion,
                    JIPipeApplicationIdentity.current().getVersion());
            if (previous != null) {
                result = previous;
            }
        }

        try {
            Files.createDirectories(result);
        } catch (IOException e) {
            IJ.handleException(e);
        }
        return result;
    }

    /**
     * Returns true if the name is a plain numeric version like {@code 6.1}
     * or {@code 6.1.2404} (digits and dots only).
     *
     * @param name the directory name
     * @return if the name is a numeric version
     */
    private static boolean isNumericVersion(String name) {
        if (StringUtils.isNullOrEmpty(name)) {
            return false;
        }
        for (char c : name.toCharArray()) {
            if (!Character.isDigit(c) && c != '.') {
                return false;
            }
        }
        return !name.startsWith(".") && !name.endsWith(".");
    }

    /**
     * Gets the ImageJ directory
     *
     * @return the ImageJ directory
     */
    public static Path getImageJDir() {
        Path imageJDir = Paths.get(Prefs.getImageJDir());
        if (!imageJDir.isAbsolute())
            imageJDir = imageJDir.toAbsolutePath();
        if (!Files.isDirectory(imageJDir)) {
            try {
                Files.createDirectories(imageJDir);
            } catch (IOException e) {
                IJ.handleException(e);
            }
        }
        return imageJDir;
    }

    /**
     * Returns the user home directory using System.getProperty("user.home")
     * This is a cross-platform way to get the user's home directory
     *
     * @return the user home directory
     */
    public static Path getHomeDirectory() {
        return Paths.get(System.getProperty("user.home"));
    }

    public static Path absoluteToJIPipeUserDirRelative(Path path) {
        if (!path.isAbsolute())
            return path;
        return getJIPipeUserDir(false).relativize(path);
    }

    /**
     * Converts relative paths to absolute paths, relative to the ImageJ directory
     * Absolute paths are left unchanged
     *
     * @param path the path
     * @return absolute paths
     */
    public static Path relativeJIPipeUserDirToAbsolute(Path path) {
        if (path.isAbsolute())
            return path;
        return getJIPipeUserDir(false).resolve(path);
    }

    /**
     * Ensures that the path exists and is empty
     *
     * @param parent the parent component for the dialog box
     * @param path   the path
     * @return if the operation was successful
     */
    public static boolean ensureEmptyFolder(Component parent, Path path) {
        if (Files.isRegularFile(path)) {
            return false;
        }
        if (Files.isDirectory(path)) {
            try {
                if (Files.list(path).findAny().isPresent()) {
                    Optional<Button> response = JIPipeDesktopDialogs.choose(parent,
                            "Empty directory expected",
                            "The selected directory '" + path + "' is not empty! Remove contents and continue?",
                            Button.YES, Button.NO, Button.CANCEL);
                    if (response.orElse(null) == Button.YES) {
                        deleteDirectoryRecursively(path, new JIPipeProgressInfo());
                        Files.createDirectories(path);
                        return true;
                    } else if (response.orElse(null) == Button.NO) {
                        return true;
                    } else {
                        return false;
                    }
                } else {
                    return true;
                }
            } catch (IOException e) {
                e.printStackTrace();
                return false;
            }
        } else {
            try {
                Files.createDirectories(path);
            } catch (IOException e) {
                e.printStackTrace();
                return false;
            }
            return true;
        }
    }

    /**
     * Ensures that the file name of the path has one of the provided extensions
     *
     * @param path                  the path
     * @param extension             the extension (should include the dot)
     * @param alternativeExtensions alternative extensions that are also valid (should include the dot)
     * @return path with a filename that has the provided extension
     */
    public static Path ensureExtension(Path path, String extension, String... alternativeExtensions) {
        if (path.getFileName().toString().endsWith(extension))
            return path;
        for (String ext : alternativeExtensions) {
            if (path.getFileName().toString().endsWith(ext))
                return path;
        }
        if (path.getParent() != null) {
            return path.getParent().resolve(path.getFileName() + extension);
        } else {
            return Paths.get(path + extension);
        }
    }

    /**
     * Checks if the given path points to a JIPipe 6 (JIPX) project file.
     *
     * @param path the path (null-safe)
     * @return true if the file name ends with {@code .jipx} (case-insensitive)
     */
    public static boolean isJipxPath(Path path) {
        if (path == null || path.getFileName() == null) {
            return false;
        }
        return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jipx");
    }

    /**
     * Checks if the given path points to a legacy JIPipe project file.
     *
     * @param path the path (null-safe)
     * @return true if the file name ends with {@code .jip} (case-insensitive)
     */
    public static boolean isJipPath(Path path) {
        if (path == null || path.getFileName() == null) {
            return false;
        }
        return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jip");
    }

    /**
     * Replaces the file extension of the path, preserving the base name's
     * original casing: {@code /a/Proj.jip} with {@code (".jip", ".jipx")}
     * yields {@code /a/Proj.jipx}.
     * <p>
     * If the file name does not end with {@code oldExtension}
     * (case-insensitive), the path is returned unchanged - in particular,
     * {@code .jipx} is <b>not</b> treated as an acceptable alternative
     * (unlike {@link #ensureExtension}).
     *
     * @param path         the path (null-safe)
     * @param oldExtension the extension to replace (should include the dot)
     * @param newExtension the replacement extension (should include the dot)
     * @return the path with the replaced extension, or the path unchanged
     */
    public static Path replaceExtension(Path path, String oldExtension, String newExtension) {
        if (path == null) {
            return null;
        }
        Path fileName = path.getFileName();
        if (fileName == null) {
            return path;
        }
        String name = fileName.toString();
        if (!name.toLowerCase(Locale.ROOT).endsWith(oldExtension)) {
            return path;
        }
        Path base = path.getParent();
        String replaced = name.substring(0, name.length() - oldExtension.length()) + newExtension;
        if (base != null) {
            return base.resolve(replaced);
        }
        return Paths.get(replaced);
    }

    /**
     * Finds the JIPipe 6 ({@code .jipx}) sibling of the given legacy
     * {@code .jip} project path, if it exists.
     * <p>
     * A legacy {@code .jip} save can produce a {@code .jipx} sibling
     * (the migration prompt). When opening the {@code .jip}, its
     * existing {@code .jipx} sibling is offered as an alternative - the
     * user decides which version is current. The offer is purely
     * existence-based on purpose: last-modified times are an unreliable
     * signal (projects are frequently copied between NAS shares, SFTP
     * and USB drives, which preserve or reset mtimes arbitrarily).
     *
     * @param jipPath the legacy project path (null-safe)
     * @return the existing {@code .jipx} sibling, or {@code null}
     */
    public static Path findJipxSibling(Path jipPath) {
        if (!isJipPath(jipPath)) {
            return null;
        }
        Path jipxPath = replaceExtension(jipPath, ".jip", ".jipx");
        if (!Files.isRegularFile(jipxPath)) {
            return null;
        }
        return jipxPath;
    }

    /**
     * Ensures that the parent directories of the path exist.
     * If the parent directory is null, nothing will be done
     *
     * @param path the path
     */
    public static void ensureParentDirectoriesExist(Path path) {
        if (path.getParent() != null) {
            try {
                Files.createDirectories(path.getParent());
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
    }

    /**
     * Returns the first path if it exists or the alternative path if it doesn't
     *
     * @param firstChoice the first choice. can be null.
     * @param alternative the alternative
     * @return firstChoice if it is not null and if it does exist, alternative instead
     */
    public static Path orElse(Path firstChoice, Path alternative) {
        if (firstChoice != null && Files.exists(firstChoice)) {
            return firstChoice;
        } else {
            return alternative;
        }
    }

    /**
     * Marks all files in that directory as Unix executable
     *
     * @param dir          the directory
     * @param progressInfo the progress
     */
    public static void makeAllUnixExecutable(Path dir, JIPipeProgressInfo progressInfo) {
        progressInfo.log("Postprocess: Marking all files in " + dir + " as executable");
        for (Path path : PathUtils.findFilesByExtensionIn(dir)) {
            if (Files.isRegularFile(path)) {
                progressInfo.log(" - chmod +x " + path);
                PathUtils.makeUnixExecutable(path);
            }
        }
    }

    /**
     * Create a unique subdirectory rooted at system-wide temporary directory
     *
     * @param prefix the prefix (can be null, but not recommended)
     * @return the temporary directory
     */
    public static Path createGlobalTempDirectory(String prefix) {
        Path rootDir = Paths.get(System.getProperty("java.io.tmpdir"));
        return createTempSubDirectory(rootDir, prefix);
    }

    /**
     * Create a unique subdirectory rooted at the root path
     *
     * @param root the root directory
     * @return the temporary directory
     */
    public static Path createTempSubDirectory(Path root) {
        return createTempSubDirectory(root, null);
    }

    /**
     * Create a unique subdirectory rooted at the root path
     *
     * @param root   the root directory
     * @param prefix the prefix (can be null)
     * @return the temporary directory
     */
    public static Path createTempSubDirectory(Path root, String prefix) {
        try {
            Files.createDirectories(root);
            while (true) {
                Path path;
                if (StringUtils.isNullOrEmpty(prefix)) {
                    path = root.resolve(StringUtils.generateRandomString(RANDOM_TMP_CHARACTERS, RANDOM_TMP_LENGTH));
                } else {
                    path = root.resolve(StringUtils.nullToEmpty(prefix) + "-" + StringUtils.generateRandomString(RANDOM_TMP_CHARACTERS, RANDOM_TMP_LENGTH));
                }
                if (!Files.exists(path)) {
                    Files.createDirectories(path);
                    return path;
                }
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Creates a path to a file that does not exist yet
     * The file will be located in the system-wide temporary path
     *
     * @param prefix the file name prefix (can be null)
     * @param suffix the file name suffix (can be null)
     * @return the path
     */
    public static Path createGlobalTempFilePath(String prefix, String suffix) {
        Path rootDir = Paths.get(System.getProperty("java.io.tmpdir"));
        return createSubTempFilePath(rootDir, prefix, suffix);
    }

    /**
     * Creates a path to a file that does not exist yet
     *
     * @param root   the root directory
     * @param prefix the file name prefix (can be null)
     * @param suffix the file name suffix (can be null)
     * @return the path
     */
    public static Path createSubTempFilePath(Path root, String prefix, String suffix) {
        try {
            Files.createDirectories(root);
            while (true) {
                Path path = root.resolve(StringUtils.nullToEmpty(prefix) +
                        StringUtils.generateRandomString(RANDOM_TMP_CHARACTERS, RANDOM_TMP_LENGTH) + StringUtils.nullToEmpty(suffix));
                if (!Files.exists(path)) {
                    return path;
                }
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Same as Files.createDirectories, but throws a {@link RuntimeException}
     *
     * @param path the path
     * @return the path
     */
    public static Path createDirectories(Path path) {
        try {
            Files.createDirectories(path);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        return path;
    }

    /**
     * Checks if a file exists and is an executable
     *
     * @param path the file
     * @return if it is an executable
     */
    public static boolean isExecutable(Path path) {
        return Files.exists(path) && Files.isRegularFile(path) && Files.isExecutable(path);
    }

    public static void deleteIfExists(Path path, JIPipeProgressInfo progressInfo) {
        if (Files.isRegularFile(path)) {
            try {
                progressInfo.log("Deleting " + path);
                Files.delete(path);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        } else if (Files.isDirectory(path)) {
            progressInfo.log("Deleting " + path);
            deleteDirectoryRecursively(path, progressInfo);
        }
    }

    public static String getPathNameSafe(Path path) {
        return StringUtils.orElse(path.getFileName(), "Root");
    }

    public static List<String> disassemble(Path path) {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < path.getNameCount(); i++) {
            result.add(path.getName(i).toString());
        }
        return result;
    }

    public static String getName(Path path, int i) {
        if (i >= 0) {
            return path.getName(i).toString();
        } else {
            return path.getName(path.getNameCount() + i).toString();
        }
    }

    public static boolean isEmptyOrNonExistingDirectory(Path path) {
        // If it doesn't exist → "non-existing directory"
        if (!Files.exists(path)) {
            return true;
        }

        // If it exists but is not a directory → not considered "empty/non-existing"
        if (!Files.isDirectory(path)) {
            return false;
        }

        // If it’s a directory, check if it contains entries
        try (DirectoryStream<Path> dirStream = Files.newDirectoryStream(path)) {
            return !dirStream.iterator().hasNext(); // true if no entries
        } catch (IOException e) {
            // If we can’t read it, be conservative: assume it's not empty
            return false;
        }
    }

    /**
     * Estimates if a path is suitable as a temporary base directory by checking if it's likely to cause path length issues.
     * This heuristic considers the total path length and the remaining space for file names.
     *
     * @param path the path to evaluate
     * @return true if the path is likely suitable, false if it might cause path length issues
     */
    public static boolean isPathSuitableAsTemporaryBaseDirectory(Path path) {
        if (path == null) {
            return false;
        }

        // Convert to absolute path if not already
        Path absolutePath = path.isAbsolute() ? path : path.toAbsolutePath();

        // Get the total path length
        String pathString = absolutePath.toString();
        int pathLength = pathString.length();

        // Conservative estimates for maximum path lengths on different operating systems
        // Windows: ~260 characters (MAX_PATH)
        // Linux: typically 4096 characters
        // macOS: typically 1024 characters
        int conservativeMaxLength;
        if (SystemUtils.IS_OS_WINDOWS) {
            conservativeMaxLength = 200; // Leave room for file names
        } else if (SystemUtils.IS_OS_MAC_OSX) {
            conservativeMaxLength = 800; // Leave room for file names
        } else { // Linux and other Unix-like systems
            conservativeMaxLength = 3000; // Leave room for file names
        }

        // If the path itself is already too long, it's not suitable
        if (pathLength >= conservativeMaxLength) {
            return false;
        }

        // Check if the path is very deep (many nested directories)
        int nameCount = absolutePath.getNameCount();
        if (nameCount > 10) { // More than 10 nested directories might be problematic
            return false;
        }

        // Additional heuristic: check if the path contains many long directory names
        int totalNameLength = 0;
        for (int i = 0; i < nameCount; i++) {
            totalNameLength += absolutePath.getName(i).toString().length();
        }
        int averageNameLength = totalNameLength / nameCount;
        if (averageNameLength > 30) { // Directory names are very long on average
            return false;
        }

        // If we get here, the path seems reasonably suitable
        return true;
    }

    public static boolean isNullOrEmpty(Path path) {
        return path == null || StringUtils.isNullOrEmpty(path.toString());
    }

    public static Set<Path> ensureAbsoluteNormalized(Set<Path> paths) {
        Set<Path> result = new HashSet<>();
        for (Path path : paths) {
            if (!path.isAbsolute()) {
                result.add(getHomeDirectory().resolve(path).normalize());
            } else {
                result.add(path.normalize());
            }
        }
        return result;
    }

    public static void createKeepFile(Path path) {
        if (!Files.exists(path)) {
            try {
                Files.createFile(path);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
    }

    public static void copyFile(Path src, Path dst) {
        if (!Files.isDirectory(dst.getParent())) {
            createDirectories(dst.getParent());
        }
        try {
            Files.copy(src, dst);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public static void tryMakeUnixExecutable(Path path, JIPipeProgressInfo progressInfo) {
        try {
            makeUnixExecutable(path);
        } catch (Exception ignored) {
            progressInfo.warn("Unable to make " + path + " executable");
        }
    }

    public static void tryMakeAllUnixExecutable(Path dir, JIPipeProgressInfo progressInfo) {
        progressInfo.log("Postprocess: Marking all files in " + dir + " as executable");
        for (Path path : PathUtils.findFilesByExtensionIn(dir)) {
            if (Files.isRegularFile(path)) {
                try {
                    progressInfo.log(" - chmod +x " + path);
                    PathUtils.makeUnixExecutable(path);
                } catch (Exception ignored) {
                    progressInfo.warn("Unable to make " + path + " executable");
                }
            }
        }
    }
}
