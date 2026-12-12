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

package org.hkijena.jipipe.launcher.commands;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the same-destination guard of the headless {@code build-embedding-db}
 * command: {@code --output} and {@code --kdb-index-output} must not resolve
 * to the same file, because the KDB index write would replace the verified
 * embedding database while the run's success report claims both artifacts
 * were built. The guard rejects the combination before any work runs, and it
 * compares canonical identities that are independent of whether the
 * destination exists yet (the command creates missing parent directories
 * later in the run).
 */
class BuildEmbeddingDbDestinationTest {

    @Test
    void identicalPathsAreRejected() {
        assertTrue(BuildEmbeddingDbCommand.sameDestinationFile(
                Paths.get("build", "out.db"), Paths.get("build", "out.db")));
    }

    @Test
    void differentSpellingsOfTheSamePathAreRejected() {
        // Redundant "." segments and mixed relative/absolute spellings must
        // normalize to the same file.
        assertTrue(BuildEmbeddingDbCommand.sameDestinationFile(
                Paths.get("build", "out.db"), Paths.get("build", ".", "out.db")));
        assertTrue(BuildEmbeddingDbCommand.sameDestinationFile(
                Paths.get("build", "out.db"),
                Paths.get("build", "out.db").toAbsolutePath()));
    }

    @Test
    void differentFilesAreAccepted() {
        assertFalse(BuildEmbeddingDbCommand.sameDestinationFile(
                Paths.get("build", "out.db"), Paths.get("build", "kdb-index.json")));
        // A path that merely extends another path's name is a different file.
        assertFalse(BuildEmbeddingDbCommand.sameDestinationFile(
                Paths.get("build", "out.db"), Paths.get("build", "out.db.kdb.json")));
    }

    /**
     * The collision guard must survive symbolic aliasing in every shape the
     * run can produce. The symlink fixture is created once per test and the
     * skip is explicit (assumption) when the platform refuses symlink
     * creation, so a skipped platform is visible in the report.
     */
    @Test
    void sameFileThroughASymlinkedParentIsRejected(@TempDir Path tempDir) throws IOException {
        Path link = createRealAndLink(tempDir);
        assumeTrue(link != null,
                "symlink creation is not supported on this platform; the guard case is skipped");
        // (a) A symlink to an existing directory: both spellings name one
        // file.
        assertTrue(BuildEmbeddingDbCommand.sameDestinationFile(
                tempDir.resolve("real").resolve("out.db"), link.resolve("out.db")),
                "the same file through a symlinked parent is one destination");
        // The reverse spelling resolves identically.
        assertTrue(BuildEmbeddingDbCommand.sameDestinationFile(
                link.resolve("out.db"), tempDir.resolve("real").resolve("out.db")));
        // A different file name in the linked directory is still a different
        // file: the parent canonicalization must not over-collapse.
        assertFalse(BuildEmbeddingDbCommand.sameDestinationFile(
                tempDir.resolve("real").resolve("out.db"), link.resolve("kdb-index.json")));
    }

    /**
     * The not-yet-existing case of the finding: {@code real/new/out.db} vs
     * {@code link/new/out.db} where {@code link -> real} and {@code new}
     * does not exist yet. The command creates the missing parent later in
     * the run, so both writes would land on the same file; the guard must
     * reject the pair before any work.
     */
    @Test
    void sameFileThroughASymlinkedParentWithAMissingDirectoryIsRejected(@TempDir Path tempDir)
            throws IOException {
        Path link = createRealAndLink(tempDir);
        assumeTrue(link != null,
                "symlink creation is not supported on this platform; the guard case is skipped");
        assertFalse(Files.exists(tempDir.resolve("real").resolve("new")),
                "the fixture needs a parent directory that does not exist yet");
        assertTrue(BuildEmbeddingDbCommand.sameDestinationFile(
                tempDir.resolve("real").resolve("new").resolve("out.db"),
                link.resolve("new").resolve("out.db")),
                "both spellings resolve through the same link and would write one file");
        assertTrue(BuildEmbeddingDbCommand.sameDestinationFile(
                link.resolve("new").resolve("out.db"),
                tempDir.resolve("real").resolve("new").resolve("out.db")));
    }

    /**
     * A {@code ..} in the path must not defeat the canonicalization: the
     * spelling that crosses the (non-existing) {@code new} segment must
     * collapse onto the plain spelling of the same file.
     */
    @Test
    void dotDotSpellingsCollapse(@TempDir Path tempDir) throws IOException {
        Path real = Files.createDirectories(tempDir.resolve("real"));
        // The file does not exist yet; the comparison must still hold.
        assertEquals(BuildEmbeddingDbCommand.canonicalize(real.resolve("out.db")),
                BuildEmbeddingDbCommand.canonicalize(real.resolve("new").resolve("..").resolve("out.db")),
                "a .. over a non-existing segment is a textual cancellation, not a different file");
        // The same through a symlinked parent.
        Path link = createRealAndLink(tempDir);
        assumeTrue(link != null,
                "symlink creation is not supported on this platform; the guard case is skipped");
        assertTrue(BuildEmbeddingDbCommand.sameDestinationFile(
                real.resolve("out.db"),
                link.resolve("new").resolve("..").resolve("out.db")),
                "the .. spelling through the link names the same file as the plain spelling");
    }

    /**
     * The exact reviewer case of round 3: {@code link -> root} and {@code
     * missing} not yet existing. {@code root/missing/../link/missing/sub/
     * out.db} cancels the missing segment and then re-enters the real tree
     * through the link, so both spellings resolve to the same file once the
     * command's probe creates {@code missing/sub} - and the guard must
     * already treat them as one file before that. Textual cancellation
     * without resuming real-path resolution treats them as distinct, which
     * let the KDB publication replace the verified JEMB.
     */
    @Test
    void dotDotThatCancelsAndThenReentersThroughALinkIsOneFile(@TempDir Path tempDir) throws IOException {
        Path root = Files.createDirectories(tempDir.resolve("root"));
        // The link lives inside root and points at root itself: after the ..
        // cancels the missing segment, the crossed spelling re-enters root
        // through this link.
        Path link = root.resolve("link");
        createLink(link, root);
        assumeTrue(Files.isSymbolicLink(link),
                "symlink creation is not supported on this platform; the guard case is skipped");
        assertFalse(Files.exists(root.resolve("missing")),
                "the fixture needs the segment that the .. cancels to be missing");
        Path plain = root.resolve("missing").resolve("sub").resolve("out.db");
        Path crossed = root.resolve("missing").resolve("..")
                .resolve("link").resolve("missing").resolve("sub").resolve("out.db");
        // Guard time: the prediction must already equate the spellings.
        assertTrue(BuildEmbeddingDbCommand.sameDestinationFile(plain, crossed),
                "both spellings resolve through the same link once the missing parents exist");
        // The invariant: create the file through one spelling (the way the
        // JEMB probe creates the parents), and a stat of the other spelling
        // resolves to the same inode.
        Files.createDirectories(plain.getParent());
        Files.writeString(plain, "jemb");
        assertEquals(
                Files.readAttributes(crossed, java.nio.file.attribute.BasicFileAttributes.class).fileKey(),
                Files.readAttributes(plain, java.nio.file.attribute.BasicFileAttributes.class).fileKey(),
                "after creation both spellings must stat the same file");
    }

    /**
     * A {@code ..} that follows a symlink pointing elsewhere must resolve
     * after dereferencing the link (POSIX), not cancel the link textually:
     * {@code link2/../x} with {@code link2 -> other/deeper} is {@code
     * other/x}, not {@code root/x}.
     */
    @Test
    void dotDotAfterALinkResolvesTheLinkFirst(@TempDir Path tempDir) throws IOException {
        Path root = Files.createDirectories(tempDir.resolve("root"));
        Path deeper = Files.createDirectories(root.resolve("other").resolve("deeper"));
        Path link2 = root.resolve("link2");
        createLink(link2, deeper);
        assumeTrue(Files.isSymbolicLink(link2),
                "symlink creation is not supported on this platform; the guard case is skipped");
        Path throughLink = root.resolve("link2").resolve("..").resolve("x");
        Path direct = root.resolve("other").resolve("x");
        // The dereferenced spelling is the direct spelling of the same file;
        // a textual cancellation would have produced root/x instead.
        assertEquals(BuildEmbeddingDbCommand.canonicalize(direct),
                BuildEmbeddingDbCommand.canonicalize(throughLink),
                "link2/.. must resolve to the link target's parent, not the link's literal parent");
        assertNotEquals(BuildEmbeddingDbCommand.canonicalize(root.resolve("x")),
                BuildEmbeddingDbCommand.canonicalize(throughLink),
                "a textual cancellation would wrongly produce root/x");
        // The invariant: create the file through the direct spelling, and a
        // stat of the link spelling resolves to it.
        Files.writeString(direct, "x");
        assertEquals(
                Files.readAttributes(throughLink, java.nio.file.attribute.BasicFileAttributes.class).fileKey(),
                Files.readAttributes(direct, java.nio.file.attribute.BasicFileAttributes.class).fileKey(),
                "after creation both spellings must stat the same file");
    }

    /**
     * The exact reviewer case of round 4: {@code root/link -> root/missing}
     * where {@code missing} does not exist yet. Both {@code
     * root/link/out.db} (through the dangling link) and {@code
     * root/missing/out.db} are missing files, so an exists() probe appends
     * both verbatim and calls them distinct; once the command's probe
     * creates {@code root/missing}, both resolve to the same file and the
     * KDB publication could replace the verified JEMB. The resolver must
     * follow the dangling link symbolically.
     */
    @Test
    void aDanglingLinkToAMissingDirectoryIsOneFile(@TempDir Path tempDir) throws IOException {
        Path root = Files.createDirectories(tempDir.resolve("root"));
        Path link = root.resolve("link");
        createLink(link, root.resolve("missing"));
        assumeTrue(Files.isSymbolicLink(link),
                "symlink creation is not supported on this platform; the guard case is skipped");
        assumeTrue(!Files.exists(root.resolve("missing")),
                "the fixture needs the link target to be missing");
        Path viaLink = link.resolve("out.db");
        Path direct = root.resolve("missing").resolve("out.db");
        // Before creation: the two spellings must already be one destination.
        assertEquals(BuildEmbeddingDbCommand.canonicalize(direct),
                BuildEmbeddingDbCommand.canonicalize(viaLink),
                "a dangling link followed symbolically names the same file as its target");
        assertTrue(BuildEmbeddingDbCommand.sameDestinationFile(direct, viaLink),
                "the guard must reject the pair before any work");
        // The probe sequence: create via one spelling (which creates the
        // missing directory), then stat via the other.
        Files.createDirectories(direct.getParent());
        Files.writeString(direct, "jemb");
        assertEquals(
                Files.readAttributes(viaLink, java.nio.file.attribute.BasicFileAttributes.class).fileKey(),
                Files.readAttributes(direct, java.nio.file.attribute.BasicFileAttributes.class).fileKey(),
                "after the probe created the target, both spellings must stat the same file");
    }

    @Test
    void aSelfReferencingLinkStopsAtTheHopLimit(@TempDir Path tempDir) throws IOException {
        Path link = tempDir.resolve("a");
        createLink(link, Path.of("a"));
        assumeTrue(Files.isSymbolicLink(link), "symlink creation is unavailable");

        Path output = link.resolve("..").resolve("out.db");
        Path expected = tempDir.toRealPath().resolve("a").resolve("..").resolve("out.db");
        assertEquals(expected, assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> BuildEmbeddingDbCommand.canonicalize(output)));
    }

    @Test
    void aTwoHopLinkChainResolvesBeforeItsTargetExists(@TempDir Path tempDir) throws IOException {
        Path first = tempDir.resolve("first");
        Path second = tempDir.resolve("second");
        Path target = tempDir.resolve("missing");
        createLink(first, Path.of("second"));
        createLink(second, target);
        assumeTrue(Files.isSymbolicLink(first) && Files.isSymbolicLink(second),
                "symlink creation is unavailable");

        Path viaLinks = first.resolve("out.db");
        Path direct = target.resolve("out.db");
        assertFalse(Files.exists(target));
        assertEquals(BuildEmbeddingDbCommand.canonicalize(direct),
                BuildEmbeddingDbCommand.canonicalize(viaLinks));

        Files.createDirectory(target);
        Files.writeString(direct, "jemb");
        assertTrue(Files.isSameFile(direct, viaLinks));
    }

    /**
     * Distinct destinations stay distinct: the canonicalization must not
     * over-collapse unrelated paths, including two non-existing files in the
     * same directory.
     */
    @Test
    void distinctPathsAreStillAllowed(@TempDir Path tempDir) throws IOException {
        Path real = Files.createDirectories(tempDir.resolve("real"));
        assertNotEquals(BuildEmbeddingDbCommand.canonicalize(real.resolve("out.db")),
                BuildEmbeddingDbCommand.canonicalize(real.resolve("kdb-index.json")));
        assertFalse(BuildEmbeddingDbCommand.sameDestinationFile(
                real.resolve("out.db"), real.resolve("kdb-index.json")));
        // Two missing subdirectories with different names are different
        // destinations.
        assertFalse(BuildEmbeddingDbCommand.sameDestinationFile(
                real.resolve("one").resolve("out.db"), real.resolve("two").resolve("out.db")));
    }

    /**
     * Creates {@code tempDir/real} and the symlink {@code tempDir/link}
     * pointing at it. Returns the link, or null when the platform refuses
     * symlink creation (the caller skips with an assumption, visibly).
     */
    private static Path createRealAndLink(Path tempDir) throws IOException {
        Path real = Files.createDirectories(tempDir.resolve("real"));
        Path link = tempDir.resolve("link");
        createLink(link, real);
        return Files.isSymbolicLink(link) ? link : null;
    }

    /**
     * Creates a symbolic link, ignoring the failure modes of platforms that
     * refuse them (the callers check {@code isSymbolicLink} and skip with a
     * visible assumption).
     */
    private static void createLink(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException e) {
            // The platform refuses symlink creation (some Windows
            // configurations; the real pipeline runs on Linux, where it
            // works). The caller's assumption makes the skip visible.
        }
    }

    @Test
    void missingFlagsAreAccepted() {
        // The guard only applies when both flags are present.
        assertFalse(BuildEmbeddingDbCommand.sameDestinationFile(null, Paths.get("kdb-index.json")));
        assertFalse(BuildEmbeddingDbCommand.sameDestinationFile(Paths.get("out.db"), null));
        assertFalse(BuildEmbeddingDbCommand.sameDestinationFile(null, null));
    }
}
