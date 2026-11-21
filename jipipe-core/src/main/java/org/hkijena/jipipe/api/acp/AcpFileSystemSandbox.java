package org.hkijena.jipipe.api.acp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * A fail-closed file system sandbox for one ACP session: the set of root
 * directories (the session's working directory plus any additional
 * directories) that the session's agent may read from and write to.
 * <p>
 * Every access is resolved to its real location with
 * {@link Path#toRealPath()} before it is checked against the roots, so a
 * path that escapes the root set with {@code ..} or through a symbolic link
 * is refused: the resolved target, not the spelled path, is what is
 * compared. A root that does not exist (or cannot be resolved) provides no
 * allowed area, and any resolution failure anywhere in an access check is
 * answered as a violation. The sandbox is immutable and thread-safe: the
 * roots are fixed at construction and the read/write methods are stateless.
 * <p>
 * Residual race: a file inside a root that is swapped for a symbolic link
 * between the resolution and the file operation could escape the root set.
 * This window is not reachable by an agent through the exposed API (it
 * cannot create links), and closing it entirely would need the file
 * operation itself to be atomic with the check.
 * <p>
 * This class is engine-pure: it has no dependency on the ACP SDK. Access it
 * through the {@code AcpConnection} file system handlers, which map
 * {@link SandboxViolationException} to the JSON-RPC invalid-params error.
 */
public class AcpFileSystemSandbox {
    /** The resolved real roots; a candidate is allowed when it is at or below one of them. */
    private final List<Path> realRoots;

    /**
     * Creates a sandbox rooted at {@code cwd} plus the additional directories.
     * Each root is resolved to its real path once here; a root that cannot be
     * resolved (for example, it does not exist) is skipped, so it allows no
     * paths. The sandbox is immutable and thread-safe afterwards.
     *
     * @param cwd                   the session's working directory, the primary root
     * @param additionalDirectories extra roots the session may reach, or null for none
     */
    public AcpFileSystemSandbox(Path cwd, List<Path> additionalDirectories) {
        List<Path> roots = new ArrayList<>();
        addRoot(roots, cwd);
        if (additionalDirectories != null) {
            for (Path additional : additionalDirectories) {
                addRoot(roots, additional);
            }
        }
        this.realRoots = List.copyOf(roots);
    }

    private static void addRoot(List<Path> roots, Path root) {
        if (root == null) {
            return;
        }
        try {
            Path real = root.toRealPath();
            if (!roots.contains(real)) {
                roots.add(real);
            }
        } catch (Exception e) {
            // Unresolvable root: it provides no allowed area (fail-closed).
        }
    }

    /**
     * Whether the path is inside the sandbox. Both the candidate and every
     * root are resolved to their real locations, so {@code ..} segments and
     * symbolic links that point outside the roots are refused. The candidate
     * must exist for this to return true; a path that does not exist, or
     * whose real location cannot be determined, is refused.
     *
     * @param absolutePath the path to check
     * @return true only when the resolved path is at or below a resolved root
     */
    public boolean isAllowed(Path absolutePath) {
        if (absolutePath == null || realRoots.isEmpty()) {
            return false;
        }
        Path real;
        try {
            real = absolutePath.toRealPath();
        } catch (Exception e) {
            return false;
        }
        return isAllowedResolved(real);
    }

    /**
     * Whether the path, as an ACP session supplies it (as a string), is inside the
     * sandbox, allowing for a file that does not exist yet. This is the predicate
     * the {@code AcpConnection} installs as a session's path guard, so it must accept
     * a not-yet-existing write target: the target's existing prefix is resolved to
     * its real location and checked, and the missing tail is allowed because it
     * cannot point outside the roots (it does not exist yet). A path whose whole
     * existing ancestor does not resolve is refused.
     *
     * @param path the path, as spelled in the ACP request
     * @return true only when the path, or its existing prefix, is inside a root
     */
    public boolean isAllowed(String path) {
        if (path == null || realRoots.isEmpty()) {
            return false;
        }
        java.nio.file.Path candidate;
        try {
            candidate = Path.of(path);
        } catch (java.nio.file.InvalidPathException e) {
            return false;
        }
        try {
            return isAllowedResolved(resolveRealForWrite(candidate));
        } catch (SandboxViolationException e) {
            return false;
        }
    }

    /**
     * Whether an already-resolved real path is at or below one of the roots.
     */
    private boolean isAllowedResolved(Path real) {
        for (Path root : realRoots) {
            if (real.startsWith(root)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Reads a text file, optionally restricted to a range of lines. The path
     * must be allowed (see {@link #isAllowed(Path)}); the file is read from
     * its resolved real location. Lines are split on {@code \n}; {@code line}
     * is the 1-based first line to return and {@code limit} the maximum
     * number of lines to return. A {@code null} line starts at the first
     * line, and a {@code null} limit returns to the end of the file. Each
     * returned line is followed by a {@code \n}, so a single-line read of a
     * normal file yields {@code "line\n"}.
     *
     * @param absolutePath the file to read
     * @param line         the 1-based first line, or null for the first line
     * @param limit        the most lines to return, or null for all remaining
     * @return the requested lines, each terminated by a newline
     * @throws SandboxViolationException if the path is not allowed or cannot be resolved
     */
    public String read(Path absolutePath, Integer line, Integer limit) {
        Path real = resolveReal(absolutePath);
        requireAllowed(real);
        String content;
        try {
            content = Files.readString(real);
        } catch (IOException e) {
            throw new SandboxViolationException("Cannot read file: " + real, e);
        }
        return sliceLines(content, line, limit);
    }

    /**
     * Writes a text file, truncating it if it exists and creating it if it
     * does not. It does not create missing parent directories: if a parent
     * directory is absent the write fails with {@link IOException}. The path
     * must be allowed; the file is written at its resolved real location. A
     * not-yet-existing file is checked by resolving its existing prefix to
     * its real path: the missing tail cannot point outside the roots, because
     * it does not exist yet.
     *
     * @param absolutePath the file to write
     * @param content      the full new content of the file
     * @throws SandboxViolationException if the path is not allowed or cannot be resolved
     * @throws IOException               if the file cannot be written, for example
     *                                   because a parent directory does not exist
     */
    public void write(Path absolutePath, String content) throws IOException {
        Path real = resolveRealForWrite(absolutePath);
        requireAllowed(real);
        Files.writeString(real, content);
    }

    /**
     * Resolves an existing path to its real location, refusing on any failure.
     * Used for reads, where the file must exist.
     */
    private Path resolveReal(Path absolutePath) {
        if (absolutePath == null) {
            throw new SandboxViolationException("Path must not be null");
        }
        try {
            return absolutePath.toRealPath();
        } catch (Exception e) {
            throw new SandboxViolationException("Cannot resolve path: " + absolutePath, e);
        }
    }

    /**
     * Resolves a write target that may not exist yet: walk up (without
     * following symbolic links) to the nearest existing ancestor, resolve it
     * to its real path, and re-append the missing tail. The missing tail
     * cannot escape the roots, since it does not exist yet; an existing
     * ancestor that is a link is resolved to its real target by
     * {@link Path#toRealPath()}, so a link out of the roots is caught.
     */
    private Path resolveRealForWrite(Path absolutePath) {
        if (absolutePath == null) {
            throw new SandboxViolationException("Path must not be null");
        }
        Path current = absolutePath;
        Deque<String> missingTail = new ArrayDeque<>();
        while (true) {
            if (exists(current)) {
                break;
            }
            Path name = current.getFileName();
            Path parent = current.getParent();
            if (name == null || parent == null) {
                throw new SandboxViolationException("Path does not exist: " + absolutePath);
            }
            missingTail.addFirst(name.toString());
            current = parent;
        }
        Path realPrefix;
        try {
            realPrefix = current.toRealPath();
        } catch (Exception e) {
            throw new SandboxViolationException("Cannot resolve path: " + absolutePath, e);
        }
        Path real = realPrefix;
        for (String name : missingTail) {
            real = real.resolve(name);
        }
        return real;
    }

    private static boolean exists(Path path) {
        try {
            return Files.exists(path, LinkOption.NOFOLLOW_LINKS);
        } catch (SecurityException e) {
            return false;
        }
    }

    /**
     * Asserts that a resolved real path is inside the roots, throwing a
     * violation otherwise.
     */
    private void requireAllowed(Path real) {
        for (Path root : realRoots) {
            if (real.startsWith(root)) {
                return;
            }
        }
        throw new SandboxViolationException("Path is outside the sandbox root set: " + real);
    }

    /**
     * Splits content on newlines and returns the requested 1-based line range,
     * each returned line followed by a newline.
     */
    private static String sliceLines(String content, Integer line, Integer limit) {
        String[] lines = content.split("\n", -1);
        int start = (line == null || line < 1) ? 0 : line - 1;
        if (start > lines.length) {
            start = lines.length;
        }
        int count = (limit == null || limit < 0) ? lines.length - start : limit;
        int end = Math.min(lines.length, start + count);
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < end; i++) {
            sb.append(lines[i]).append('\n');
        }
        return sb.toString();
    }
}
