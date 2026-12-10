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

import java.nio.file.Paths;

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

    @Test
    void missingFlagsAreAccepted() {
        // The guard only applies when both flags are present.
        assertFalse(BuildEmbeddingDbCommand.sameDestinationFile(null, Paths.get("kdb-index.json")));
        assertFalse(BuildEmbeddingDbCommand.sameDestinationFile(Paths.get("out.db"), null));
        assertFalse(BuildEmbeddingDbCommand.sameDestinationFile(null, null));
    }
}
