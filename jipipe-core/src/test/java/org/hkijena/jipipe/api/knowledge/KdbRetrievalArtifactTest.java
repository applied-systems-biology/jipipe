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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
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
        KdbRetrievalArtifact.Artifact loaded = loadedArtifact(KdbRetrievalArtifact.load(out));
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
        KdbRetrievalArtifact.LoadOutcome outcome = KdbRetrievalArtifact.load(bad);
        KdbRetrievalArtifact.LoadOutcome.Rejected rejected = assertInstanceOf(
                KdbRetrievalArtifact.LoadOutcome.Rejected.class, outcome);
        assertEquals(KdbRetrievalArtifact.RejectReason.UNSUPPORTED_FORMAT, rejected.reason());
        assertTrue(rejected.detail().contains("jipipe-kdb-index-999"),
                "the detail must name the wrong marker: " + rejected.detail());
        Path garbage = dir.resolve("garbage.json");
        Files.writeString(garbage, "{not json");
        assertEquals(KdbRetrievalArtifact.RejectReason.MALFORMED_JSON,
                rejectedOutcome(KdbRetrievalArtifact.load(garbage)).reason());
        // A missing file is the absent outcome: the silent case.
        assertInstanceOf(KdbRetrievalArtifact.LoadOutcome.Absent.class,
                KdbRetrievalArtifact.load(dir.resolve("missing.json")));
    }

    /**
     * A path that exists but is not a regular file (a directory placed at
     * the artifact name) is a rejected artifact, not an absent one: the
     * bundle carries something unusable at the artifact name and the
     * serving warning must say so.
     */
    @Test
    void aNonRegularFileAtTheArtifactPathIsRejected() throws Exception {
        Path directory = Files.createDirectories(dir.resolve("kdb-index.json"));
        KdbRetrievalArtifact.LoadOutcome.Rejected rejected = rejectedOutcome(
                KdbRetrievalArtifact.load(directory));
        assertEquals(KdbRetrievalArtifact.RejectReason.NOT_A_REGULAR_FILE, rejected.reason());
        assertTrue(rejected.detail().contains("not a regular file"),
                "the detail must name the cause: " + rejected.detail());
    }

    /**
     * Duplicate document keys are their own rejection reason, with the
     * duplicated key in the detail: a duplicate payload reads differently
     * from a malformed or wrong-format file in the serving warning.
     */
    @Test
    void duplicateDocumentKeysAreRejectedWithTheirOwnReason() throws Exception {
        Path file = dir.resolve("duplicate.json");
        Files.writeString(file, """
                {
                  "format" : "jipipe-kdb-index-1",
                  "generator" : "test",
                  "corpusHash" : "abc",
                  "documents" : [ {
                    "entryKey" : "test/a",
                    "tokens" : [ "alpha" ]
                  }, {
                    "entryKey" : "test/a",
                    "tokens" : [ "beta" ]
                  } ],
                  "edges" : [ ],
                  "snapshot" : [ ]
                }
                """);
        KdbRetrievalArtifact.LoadOutcome.Rejected rejected = rejectedOutcome(
                KdbRetrievalArtifact.load(file));
        assertEquals(KdbRetrievalArtifact.RejectReason.DUPLICATE_DOCUMENT_KEY, rejected.reason());
        assertTrue(rejected.detail().contains("test/a"),
                "the detail must name the duplicated key: " + rejected.detail());
    }

    /**
     * A structurally broken body section is a rejection with a detail
     * naming the section, not an empty result.
     */
    @Test
    void aStructurallyBrokenBodyIsRejectedWithADetail() throws Exception {
        Path file = dir.resolve("structural.json");
        Files.writeString(file, """
                {
                  "format" : "jipipe-kdb-index-1",
                  "generator" : "test",
                  "corpusHash" : "abc",
                  "documents" : "not an array",
                  "edges" : [ ],
                  "snapshot" : [ ]
                }
                """);
        KdbRetrievalArtifact.LoadOutcome.Rejected rejected = rejectedOutcome(
                KdbRetrievalArtifact.load(file));
        assertEquals(KdbRetrievalArtifact.RejectReason.STRUCTURAL, rejected.reason());
        assertTrue(rejected.detail().contains("documents"),
                "the detail must name the broken section: " + rejected.detail());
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
     * The documented field order of the written JSON (format, generator,
     * corpusHash, documents, edges, snapshot) and the trailing newline are
     * part of the byte-determinism contract: a writer that reorders fields
     * or drops the newline changes every shipped byte for no reason.
     */
    @Test
    void writtenJsonHasTheDocumentedFieldOrderAndTrailingNewline() throws Exception {
        Path out = dir.resolve("order.json");
        KdbRetrievalArtifact.write(fixtureArtifact(), out);
        String json = Files.readString(out);
        assertTrue(json.endsWith("\n"), "the artifact must end with a trailing newline");
        int format = json.indexOf("\"format\"");
        int generator = json.indexOf("\"generator\"");
        int corpusHash = json.indexOf("\"corpusHash\"");
        int documents = json.indexOf("\"documents\"");
        int edges = json.indexOf("\"edges\"");
        int snapshot = json.indexOf("\"snapshot\"");
        assertTrue(format >= 0 && generator >= 0 && corpusHash >= 0
                        && documents >= 0 && edges >= 0 && snapshot >= 0,
                "every top-level field must be present");
        assertTrue(format < generator && generator < corpusHash
                        && corpusHash < documents && documents < edges && edges < snapshot,
                "the fields must appear in the documented order");
    }

    /**
     * Snapshot lanes are written in the canonical lane order (lexical,
     * vector, relation): the fixture entry's lanes are handed over in a
     * non-canonical order and the writer must reorder them, so the persisted
     * bytes never depend on the caller's set iteration order.
     */
    @Test
    void writtenLanesAreInCanonicalOrder() throws Exception {
        KdbRetrievalArtifact.Artifact artifact = new KdbRetrievalArtifact.Artifact(
                new KdbRetrievalArtifact.Header(KdbRetrievalArtifact.FORMAT, "test", "abc"),
                new LinkedHashMap<>(Map.of("test/a", List.of("alpha"))),
                List.of(),
                List.of(new KdbRetrievalArtifact.SnapshotRow("q", "alpha",
                        List.of(new KdbRetrievalArtifact.SnapshotEntry("test/a",
                                List.of("relation", "lexical"), 0.5)))));
        Path out = dir.resolve("lanes.json");
        KdbRetrievalArtifact.write(artifact, out);
        String json = Files.readString(out);
        assertTrue(json.indexOf("\"lexical\"") < json.indexOf("\"relation\""),
                "the canonical lane order is lexical before relation, got: " + json);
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

    /**
     * Asserts the outcome is a loaded artifact and returns it.
     */
    private static KdbRetrievalArtifact.Artifact loadedArtifact(KdbRetrievalArtifact.LoadOutcome outcome) {
        return assertInstanceOf(KdbRetrievalArtifact.LoadOutcome.Loaded.class, outcome).artifact();
    }

    /**
     * Asserts the outcome is a rejection and returns it.
     */
    private static KdbRetrievalArtifact.LoadOutcome.Rejected rejectedOutcome(
            KdbRetrievalArtifact.LoadOutcome outcome) {
        return assertInstanceOf(KdbRetrievalArtifact.LoadOutcome.Rejected.class, outcome);
    }
}
