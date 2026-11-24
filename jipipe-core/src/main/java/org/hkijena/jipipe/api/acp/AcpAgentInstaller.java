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

package org.hkijena.jipipe.api.acp;

import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.plugins.nodejs.NodeJsEnvironments;
import org.hkijena.jipipe.utils.ArchiveUtils;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Installs a catalog agent from its binary distribution: downloads the
 * platform-matching archive, verifies its SHA-256 <em>before</em> extraction,
 * extracts it with the existing {@link ArchiveUtils} (zip or tar.gz, detected
 * by the URL suffix), locates the agent's {@code cmd} binary, makes it
 * executable on POSIX, and returns the installed command's path.
 * <p>
 * The install root is {@code <userDir>/ai/acp-agents/<id>/<version>/}, so a
 * re-install of the same agent version overwrites its own directory.
 * <p>
 * This class also maps a catalog entry to an {@link AcpLaunchConfig}
 * ({@link #launchConfigFor}) and reports whether a package CLI
 * ({@code npx}, {@code uvx}) is on the {@code PATH}
 * ({@link #cliAvailable}).
 */
public final class AcpAgentInstaller {

    /**
     * The directory under the user dir that holds the installed agents.
     */
    public static final String INSTALL_DIR = "ai/acp-agents";

    /**
     * The default timeout for the binary archive download.
     */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(15);

    /**
     * The stable launch config id prefix for catalog agents: the id is
     * {@code acp:agent:<registry-id>} (persisted in session records).
     */
    public static final String LAUNCH_CONFIG_ID_PREFIX = "acp:agent:";

    private AcpAgentInstaller() {
    }

    /**
     * Installs the agent's platform-matching binary distribution.
     *
     * @param entry        the catalog entry (must declare a binary distribution)
     * @param userDir      the JIPipe user directory (the install root's parent)
     * @param progressInfo the progress info, may be null (silent)
     * @return the path of the installed command (the {@code cmd} binary)
     * @throws IOException when the agent has no binary distribution for the
     *                     current platform, the archive format is unsupported,
     *                     the download fails, the SHA-256 does not match, or
     *                     the {@code cmd} binary is not found in the archive
     */
    public static Path install(AcpAgentCatalogEntry entry, Path userDir, JIPipeProgressInfo progressInfo) throws IOException {
        JIPipeProgressInfo progress = progressInfo != null ? progressInfo : JIPipeProgressInfo.SILENT;
        AcpAgentDistribution binary = entry.distribution("binary");
        if (binary == null) {
            throw new IOException("Agent '" + entry.id() + "' has no binary distribution to install");
        }
        String platformKey = currentPlatformKey();
        AcpAgentBinary platformBinary = binary.platforms().get(platformKey);
        if (platformBinary == null) {
            throw new IOException("no binary distribution for platform " + platformKey);
        }
        progress.log("Installing ACP agent " + entry.id() + " (" + platformKey + ") ...");

        // Refuse unsupported archive formats BEFORE downloading anything, so
        // agents the installer cannot handle do not waste a (potentially
        // large) fetch. Same check as extract()'s dispatch, applied early.
        String sourceName = urlFilename(platformBinary.archiveUrl());
        if (!sourceName.endsWith(".zip") && !sourceName.endsWith(".tar.gz") && !sourceName.endsWith(".tgz")) {
            throw new IOException("Unsupported agent archive format: " + sourceName
                    + " (only .zip and .tar.gz are supported)");
        }
        if (entry.version() == null || entry.version().isBlank()) {
            throw new IOException("The agent entry '" + entry.id() + "' has no version to install");
        }
        Path installRoot = userDir.resolve(INSTALL_DIR).resolve(entry.id()).resolve(entry.version());
        Files.createDirectories(installRoot);
        Path archive = download(URI.create(platformBinary.archiveUrl()), installRoot);
        try {
            verifySha256(archive, platformBinary.sha256());
            Path extracted = installRoot.resolve("extracted");
            extract(archive, extracted, sourceName, progress);
            Path command = locateCommand(extracted, platformBinary.cmd());
            makeExecutable(command);
            return command;
        } finally {
            Files.deleteIfExists(archive);
        }
    }

    /**
     * Verifies that the file's SHA-256 hex digest equals the expected value.
     * Fail-closed: a null or blank expected digest is a mismatch, because an
     * agent binary that cannot be integrity-verified must not be extracted or
     * executed.
     *
     * @param file     the file to hash
     * @param expected the expected SHA-256 hex digest (case-insensitive); must
     *                 be non-blank
     * @throws IOException when the digest does not match, the expected digest
     *                     is blank, the file is missing, or the digest cannot
     *                     be computed
     */
    public static void verifySha256(Path file, String expected) throws IOException {
        if (expected == null || expected.isBlank()) {
            throw new IOException("SHA-256 digest missing for " + file + "; refusing to extract an unverified binary");
        }
        byte[] bytes = Files.readAllBytes(file);
        String actual = sha256Hex(bytes);
        if (!actual.equalsIgnoreCase(expected.trim())) {
            throw new IOException("SHA-256 mismatch for " + file + ": expected " + expected + ", actual " + actual);
        }
    }

    /**
     * @param bytes the bytes to hash
     * @return the SHA-256 hex digest
     * @throws IOException when the SHA-256 algorithm is unavailable
     */
    static String sha256Hex(byte[] bytes) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 is not available", e);
        }
    }

    /**
     * Reports whether a CLI executable is on the {@code PATH} (used for the
     * {@code npx}/{@code uvx} package distributions). Never throws: any
     * problem (blank name, no PATH) yields false.
     *
     * @param executable the executable name (e.g. {@code npx})
     * @return true when a regular executable file with that name is on the PATH
     */
    public static boolean cliAvailable(String executable) {
        if (executable == null || executable.isBlank()) {
            return false;
        }
        String path = System.getenv("PATH");
        if (path == null || path.isBlank()) {
            return false;
        }
        for (String dir : path.split(java.io.File.pathSeparator)) {
            if (dir.isBlank()) {
                continue;
            }
            Path candidate = Path.of(dir).resolve(executable);
            if (Files.isRegularFile(candidate) && isExecutable(candidate)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Builds the launch config for a catalog entry.
     * <ul>
     * <li>binary: command is the installed binary path (or
     *     {@code installedCommand} when null - the caller resolves it), no
     *     args, no env;</li>
     * <li>npx: command is the resolved npx launcher, args
     *     {@code [packageName] + args}, no env;</li>
     * <li>uvx: command {@code uvx}, args {@code [packageName] + args}, env from
     *     the distribution when present.</li>
     * </ul>
     * For the package kinds the required CLI is checked first: when it is not
     * available the method returns null (the caller renders "Requires Node" /
     * "Requires uv") rather than silently building a config that cannot run.
     *
     * @param entry                    the catalog entry
     * @param installedCommandOrNull   the installed binary path for a binary
     *                                 entry, or null (then the entry's binary
     *                                 is not yet installed)
     * @return the launch config, or null when the entry has no usable
     *         distribution or the required CLI is unavailable
     */
    public static AcpLaunchConfig launchConfigFor(AcpAgentCatalogEntry entry, Path installedCommandOrNull) {
        return launchConfigFor(entry, installedCommandOrNull, NodeJsEnvironments.resolveNpx());
    }

    /**
     * The injectable core of {@link #launchConfigFor(AcpAgentCatalogEntry, Path)}
     * (the test seam for the Node.js resolution): identical, but the npx
     * launcher comes in as a parameter instead of being resolved through the
     * Node.js environment chain.
     *
     * @param entry                    the catalog entry
     * @param installedCommandOrNull   the installed binary path for a binary
     *                                 entry, or null
     * @param npxOrNull                the resolved npx launcher, or null
     *                                 (then an npx entry has no usable config)
     * @return the launch config, or null when the entry has no usable
     *         distribution or the required CLI is unavailable
     */
    public static AcpLaunchConfig launchConfigFor(AcpAgentCatalogEntry entry, Path installedCommandOrNull, Path npxOrNull) {
        String kind = entry.distributionKind();
        if (kind == null) {
            return null;
        }
        AcpLaunchConfig config = new AcpLaunchConfig();
        config.setId(LAUNCH_CONFIG_ID_PREFIX + entry.id());
        config.setName(entry.name() != null ? entry.name() : entry.id());
        switch (kind) {
            case "binary" -> {
                if (installedCommandOrNull == null) {
                    return null;
                }
                config.setCommand(installedCommandOrNull.toString());
                config.setArgs(binaryArgs(entry));
            }
            case "npx" -> {
                if (npxOrNull == null) {
                    return null;
                }
                config.setCommand(npxOrNull.toString());
                config.setArgs(packageArgs(entry.distribution("npx")));
            }
            case "uvx" -> {
                if (!cliAvailable("uvx")) {
                    return null;
                }
                AcpAgentDistribution uvx = entry.distribution("uvx");
                config.setCommand("uvx");
                config.setArgs(packageArgs(uvx));
                if (uvx.env() != null) {
                    config.setEnv(uvx.env());
                }
            }
            default -> {
                // An unknown kind has no known launch shape.
                return null;
            }
        }
        return config;
    }

    /**
     * @return the package args of a package distribution: the package name
     *         first, then its declared args
     */
    private static List<String> packageArgs(AcpAgentDistribution distribution) {
        List<String> args = new ArrayList<>();
        args.add(distribution.packageName());
        args.addAll(distribution.args());
        return args;
    }

    /**
     * @param entry the catalog entry
     * @return the declared launch args of the platform binary the installer
     *         extracted, or an empty list when the platform entry is absent
     *         or declares none
     */
    private static List<String> binaryArgs(AcpAgentCatalogEntry entry) {
        AcpAgentDistribution binary = entry.distribution("binary");
        if (binary == null) {
            return List.of();
        }
        AcpAgentBinary platformBinary = binary.platforms().get(currentPlatformKey());
        return platformBinary != null ? platformBinary.args() : List.of();
    }

    /**
     * Downloads the archive to a temporary file inside the install root.
     */
    private static Path download(URI uri, Path installRoot) throws IOException {
        Path archive = installRoot.resolve("archive-" + System.nanoTime() + ".tmp");
        HttpClient client = HttpClient.newBuilder().connectTimeout(DEFAULT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL).build();
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(DEFAULT_TIMEOUT).GET().build();
        HttpResponse<Path> response;
        try {
            // ofFile(Path) creates the file or truncates it, so the pre-created
            // temp file is fine.
            response = client.send(request, HttpResponse.BodyHandlers.ofFile(archive));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("ACP agent archive download was interrupted", e);
        }
        if (response.statusCode() != 200) {
            Files.deleteIfExists(archive);
            throw new IOException("ACP agent archive download failed: HTTP " + response.statusCode() + " for " + uri);
        }
        return archive;
    }

    /**
     * Extracts the archive into the target directory, dispatching on the
     * archive's detected format (zip or tar.gz, from the download URL's
     * file name).
     */
    private static void extract(Path archive, Path targetDir, String sourceName, JIPipeProgressInfo progress)
            throws IOException {
        Files.createDirectories(targetDir);
        if (sourceName.endsWith(".zip")) {
            ArchiveUtils.decompressZipFile(archive, targetDir, progress);
        } else if (sourceName.endsWith(".tar.gz") || sourceName.endsWith(".tgz")) {
            ArchiveUtils.decompressTarGZ(archive, targetDir, progress);
        } else {
            throw new IOException("Unsupported agent archive format: " + sourceName
                    + " (only .zip and .tar.gz are supported)");
        }
    }

    /**
     * @param url the archive URL
     * @return the file name of the archive (the part after the last slash,
     *         query and fragment stripped)
     */
    static String urlFilename(String url) {
        String name = url;
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        for (String marker : new String[]{"?", "#"}) {
            int at = name.indexOf(marker);
            if (at >= 0) {
                name = name.substring(0, at);
            }
        }
        return name;
    }

    /**
     * Locates the {@code cmd} binary inside the extracted directory: a direct
     * child, or (when the archive is a single top-level folder) that folder's
     * child. The name must be a bare file name: a registry {@code cmd} with a
     * path separator or an absolute path is refused, so the executed binary
     * can never resolve outside the extraction root.
     */
    private static Path locateCommand(Path extracted, String cmd) throws IOException {
        String name = stripDotSlash(cmd);
        if (name.contains("/") || name.contains("\\") || Path.of(name).isAbsolute()) {
            throw new IOException("The agent's cmd '" + cmd + "' must be a bare file name inside the archive");
        }
        Path direct = extracted.resolve(name);
        if (Files.isRegularFile(direct)) {
            return direct;
        }
        // Fall back to a single top-level directory (many tarballs wrap the
        // binary in <name>/<version>/).
        try (var children = Files.list(extracted)) {
            List<Path> dirs = children.filter(Files::isDirectory).collect(Collectors.toList());
            for (Path dir : dirs) {
                Path nested = dir.resolve(name);
                if (Files.isRegularFile(nested)) {
                    return nested;
                }
            }
        }
        throw new IOException("The agent's binary '" + name + "' was not found in the extracted archive at " + extracted);
    }

    /**
     * @param cmd the registry {@code cmd} (e.g. {@code ./amp-acp})
     * @return the bare file name (a leading {@code ./} stripped)
     * @throws IllegalArgumentException when the cmd is blank (an
     *                                  {@link IOException} is thrown by the caller for the
     *                                  user-facing message)
     */
    static String stripDotSlash(String cmd) {
        if (cmd == null || cmd.isBlank()) {
            throw new IllegalArgumentException("The agent's binary has no cmd to locate");
        }
        String name = cmd.trim();
        if (name.startsWith("./")) {
            name = name.substring(2);
        } else if (name.startsWith(".")) {
            name = name.substring(1);
        }
        return name;
    }

    /**
     * Makes a file executable on POSIX (a no-op on Windows, where the
     * executable bit is not used).
     */
    private static void makeExecutable(Path file) throws IOException {
        if (!isPosix()) {
            return;
        }
        Set<PosixFilePermission> perms = Files.getPosixFilePermissions(file);
        perms.add(PosixFilePermission.OWNER_EXECUTE);
        perms.add(PosixFilePermission.GROUP_EXECUTE);
        perms.add(PosixFilePermission.OTHERS_EXECUTE);
        Files.setPosixFilePermissions(file, perms);
    }

    private static boolean isPosix() {
        return Path.of("").getFileSystem().supportedFileAttributeViews().contains("posix");
    }

    private static boolean isExecutable(Path file) {
        if (isPosix()) {
            try {
                return Files.getPosixFilePermissions(file).contains(PosixFilePermission.OWNER_EXECUTE);
            } catch (IOException e) {
                return Files.isReadable(file);
            }
        }
        return Files.isReadable(file);
    }

    /**
     * @return the platform key for the current JVM: the registry's
     *         {@code <os>-<arch>[-musl]} keys. On Linux the musl variant is
     *         probed via a {@code /lib/ld-musl-*.so} file, falling back to the
     *         glibc key when none is present.
     */
    public static String currentPlatformKey() {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(java.util.Locale.ROOT);
        String osKey = os.contains("win") ? "windows" : (os.contains("mac") || os.contains("darwin") ? "darwin" : "linux");
        String archKey = switch (arch) {
            case "aarch64", "arm64" -> "aarch64";
            case "amd64", "x86_64" -> "x86_64";
            default -> "x86_64";
        };
        if ("linux".equals(osKey) && isMusl()) {
            return osKey + "-" + archKey + "-musl";
        }
        return osKey + "-" + archKey;
    }

    /**
     * @return true when the running Linux is musl-based (a
     *         {@code /lib/ld-musl-*.so} loader exists), false otherwise
     *         (including non-Linux, where the glibc key applies)
     */
    private static boolean isMusl() {
        Path lib = Path.of("/lib");
        if (!Files.isDirectory(lib)) {
            return false;
        }
        try (var files = Files.list(lib)) {
            return files.anyMatch(p -> {
                String n = p.getFileName().toString();
                return n.startsWith("ld-musl-") && n.endsWith(".so");
            });
        } catch (IOException e) {
            return false;
        }
    }
}
