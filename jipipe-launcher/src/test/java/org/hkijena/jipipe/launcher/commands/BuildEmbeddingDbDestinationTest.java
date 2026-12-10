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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
        try {
            Files.createSymbolicLink(link, real);
            return link;
        } catch (IOException | UnsupportedOperationException e) {
            // The platform refuses symlink creation (some Windows
            // configurations; the real pipeline runs on Linux, where it
            // works). Returning null makes the caller's assumption skip.
            return null;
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
