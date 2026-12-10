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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the same-destination guard of the headless {@code build-embedding-db}
 * command: {@code --output} and {@code --kdb-index-output} must not resolve
 * to the same file, because the KDB index write would replace the verified
 * embedding database while the run's success report claims both artifacts
 * were built. The guard rejects the combination before any work runs.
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
     * The collision guard must survive symbolic aliasing: two spellings of
     * the same destination through a symlinked parent directory name one
     * file, and the guard must reject them together. That is the dangerous
     * alias for the staged writes: moving into {@code link/out.db} lands in
     * the linked directory, so it would replace {@code real/out.db}.
     * Assumption-guarded: symlink creation is unsupported on some platforms
     * and CI runners.
     */
    @Test
    void sameFileThroughASymlinkedParentIsRejected(@TempDir Path tempDir) throws IOException {
        Path real = Files.createDirectories(tempDir.resolve("real"));
        Path link = tempDir.resolve("link");
        try {
            Files.createSymbolicLink(link, real);
        } catch (IOException | UnsupportedOperationException e) {
            // The platform refuses symlink creation: the case cannot be
            // exercised here (the real pipeline runs on Linux, where it can).
            return;
        }
        assertTrue(BuildEmbeddingDbCommand.sameDestinationFile(
                real.resolve("out.db"), link.resolve("out.db")),
                "the same file through a symlinked parent is one destination");
        // The reverse spelling resolves identically.
        assertTrue(BuildEmbeddingDbCommand.sameDestinationFile(
                link.resolve("out.db"), real.resolve("out.db")));
        // A different file name in the linked directory is still a different
        // file: the parent canonicalization must not over-collapse.
        assertFalse(BuildEmbeddingDbCommand.sameDestinationFile(
                real.resolve("out.db"), link.resolve("kdb-index.json")));
    }

    @Test
    void missingFlagsAreAccepted() {
        // The guard only applies when both flags are present.
        assertFalse(BuildEmbeddingDbCommand.sameDestinationFile(null, Paths.get("kdb-index.json")));
        assertFalse(BuildEmbeddingDbCommand.sameDestinationFile(Paths.get("out.db"), null));
        assertFalse(BuildEmbeddingDbCommand.sameDestinationFile(null, null));
    }
}
