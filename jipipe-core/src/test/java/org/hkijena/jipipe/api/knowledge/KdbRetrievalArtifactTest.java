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

package org.hkijena.jipipe.api.knowledge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the KDB retrieval artifact: the write/load JSON round-trip and
 * the fail-closed load behavior. The corpus content hash lives in
 * {@link KdbRetrievalArtifactGenerator} (ruling 3) and is tested there.
 */
class KdbRetrievalArtifactTest {

    @TempDir
    Path dir;

    @Test
    void writeAndLoadRoundTripPreservesEverything() throws Exception {
        KdbRetrievalArtifact.Artifact artifact = fixtureArtifact();
        Path out = dir.resolve("kdb-index.json");
        KdbRetrievalArtifact.write(artifact, out);
        KdbRetrievalArtifact.Artifact loaded = KdbRetrievalArtifact.load(out).orElseThrow();
        assertEquals(artifact.header(), loaded.header());
        assertEquals(artifact.documentTokens(), loaded.documentTokens());
        assertEquals(artifact.edges(), loaded.edges());
        assertEquals(artifact.snapshot(), loaded.snapshot());
        // exact double round-trip
        assertEquals(0.03200204813108039, loaded.snapshot().get(0).results().get(0).score(), 0.0);
    }

    @Test
    void loadReturnsEmptyForUnknownFormatAndGarbage() throws Exception {
        Path bad = dir.resolve("bad.json");
        Files.writeString(bad, "{\"format\": \"jipipe-kdb-index-999\", \"corpusHash\": \"x\"}");
        assertTrue(KdbRetrievalArtifact.load(bad).isEmpty());
        Path garbage = dir.resolve("garbage.json");
        Files.writeString(garbage, "{not json");
        assertTrue(KdbRetrievalArtifact.load(garbage).isEmpty());
        assertTrue(KdbRetrievalArtifact.load(dir.resolve("missing.json")).isEmpty());
    }

    @Test
    void writtenFileIsDeterministic() throws Exception {
        // same fixture as the round-trip test
        KdbRetrievalArtifact.Artifact artifact = fixtureArtifact();
        Path out1 = dir.resolve("one.json");
        Path out2 = dir.resolve("two.json");
        KdbRetrievalArtifact.write(artifact, out1);
        KdbRetrievalArtifact.write(artifact, out2);
        assertEquals(Files.readString(out1), Files.readString(out2));
    }

    /**
     * The shared artifact fixture used by the round-trip and the
     * determinism tests.
     */
    private static KdbRetrievalArtifact.Artifact fixtureArtifact() {
        return new KdbRetrievalArtifact.Artifact(
                new KdbRetrievalArtifact.Header(KdbRetrievalArtifact.FORMAT, "test", "abc"),
                new LinkedHashMap<>(Map.of("test/a", List.of("alpha", "beta"))),
                List.of(new KdbEntryGraph.StoredEdge("test/a", "test/b", "crossRefs")),
                List.of(new KdbRetrievalArtifact.SnapshotRow("q", "alpha",
                        List.of(new KdbRetrievalArtifact.SnapshotEntry("test/a",
                                List.of("lexical", "relation"), 0.03200204813108039)))));
    }
}
