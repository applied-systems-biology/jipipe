# KDB Retrieval Artifact Implementation Plan (Phase 1)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make KDB retrieval behavior a package-time generated, bundle-shipped artifact with a corpus hash, and replace the exact-set golden pins with the binary findability rule (exact name/id must yield the entity) plus printed best-effort observations.

**Architecture:** The corpus yaml and a committed `curated-queries.json` are the only sources. A generator (jipipe-core, thin launcher shell) builds the lexical index state (per-document token streams), the relation edge list, and a behavior snapshot, writes `kdb-index.json` fail-closed with read-back verification, and is invoked by the existing post-assembly packaging step. `KnowledgeService` serves the artifact state when the bundle file is present and its corpus hash matches, and rebuilds in memory otherwise (the normal dev path). A jipipe-core test suite enforces the binary findability contract and prints the best-effort observations.

**Tech Stack:** Java 21, Maven (multi-module), Jackson (`ObjectNode` for deterministic JSON), JUnit 5, SLF4J.

**Spec:** `docs/superpowers/specs/2026-12-10-kdb-retrieval-artifact-design.md`

**Scope:** Phase 1 only. The findable-declaration annotation, the registry completeness gate, and the node-search exact-name gate are phase 2 (own design, per the spec's Phase 2 section). All 15 existing golden queries stay corpus-level in phase 1.

## Global Constraints

- Branch: `1412-kdb-retrieval-artifact`, cut from `master`, worked in the primary checkout (no worktree). Issue anchor: #1412 (Unified KDB).
- Java 21, Maven; run tests offline: `mvn -o ...`.
- No em dashes or en dashes in code, Javadoc, comments, or strings; plain hyphens only.
- `jipipe-kdb-index-1` and all query ids are stable string literals (persisted in the shipped artifact).
- jipipe-core test suite: keep `ImageJLegacyPatcherLauncherSessionListener` and its `META-INF/services` registration untouched; never add `--add-opens` workarounds.
- The new corpus-only tests must NOT call `JIPipe.ensureInstance()` and must not touch the node registry (the contract is corpus-internal).
- Never use the `KnowledgeService` singleton in tests; construct fresh two-lane services (no vector lane).
- Do not test trivial things; no UI tests. Tests cover the binary contract, determinism, and degradation paths.
- If a verification step fails unexpectedly, stop and report; do not weaken a check to make it pass.

## Review Focus

- Corpus hash file-set precision: only `*.yaml` under `entries/` plus `curated-queries.json` count; a README or editor backup must not change the hash; an empty yaml set must fail closed. Test: Task 3.
- Token-stream reconstruction must be bit-identical to building from entries (same scores, same order). Test: Task 1.
- A missing or mismatched bundle artifact must degrade to the live in-memory rebuild and never break the knowledge base; only a present-but-mismatched artifact may warn. Test: Task 7.
- A failed generation read-back must remove the partial output file and report failure; no half-verified artifact may be written. Test: Task 5.
- Exact-title findability for generically titled entries (e.g. "Measurement") under the LIMIT 10 result set: every entry must be found by its own title; a failure names the entry. Test: Task 6.

---

### Task 1: `KdbLexicalIndex` token-stream reconstruction

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/knowledge/KdbLexicalIndex.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/knowledge/KdbLexicalIndexReconstructionTest.java`

**Interfaces:**
- Consumes: existing private constructor `KdbLexicalIndex(Map<String,Map<String,Integer>>, Map<String,Integer>, Map<String,Integer>, double)`; existing `build(List<KdbEntry>)`; package-private `documentTokens(KdbEntry)`.
- Produces: package-private `static KdbLexicalIndex fromTokenStreams(Map<String, List<String>> documentTokens)` (insertion order = document order; same scoring math as `build`).

- [ ] **Step 1: Write the failing test**

```java
package org.hkijena.jipipe.api.knowledge;

import org.junit.jupiter.api.Test;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class KdbLexicalIndexReconstructionTest {

    @Test
    void fromTokenStreamsScoresIdenticallyToBuild() {
        // Synthetic fixture with known token overlap and differing lengths
        List<KdbEntry> entries = FixtureCorpus.entries(); // 3 entries, see helper below
        KdbLexicalIndex built = KdbLexicalIndex.build(entries);
        Map<String, List<String>> streams = new LinkedHashMap<>();
        for (KdbEntry entry : entries) {
            streams.put(entry.getEntryKey(), KdbLexicalIndex.documentTokens(entry));
        }
        KdbLexicalIndex reconstructed = KdbLexicalIndex.fromTokenStreams(streams);
        for (String query : List.of("alpha beta", "gamma", "alpha gamma delta", "nothing-matches-xyz")) {
            assertIterableEquals(built.search(query, 50), reconstructed.search(query, 50),
                    "ScoredEntry records (entryKey, exact double score) must be equal for: " + query);
        }
    }

    @Test
    void fromTokenStreamsMatchesBuildOnThePackagedCorpus() {
        List<KdbEntry> entries = new KdbEntryLoader()
                .loadAll(KnowledgeService.packagedCorpusRoot()).getEntries();
        Map<String, List<String>> streams = new LinkedHashMap<>();
        for (KdbEntry entry : entries) {
            streams.put(entry.getEntryKey(), KdbLexicalIndex.documentTokens(entry));
        }
        KdbLexicalIndex built = KdbLexicalIndex.build(entries);
        KdbLexicalIndex reconstructed = KdbLexicalIndex.fromTokenStreams(streams);
        for (String query : List.of("threshold", "measurement", "annotations folder",
                "error:rename-annotation", "trackmate")) {
            assertIterableEquals(built.search(query, 50), reconstructed.search(query, 50));
        }
    }
}
```

`FixtureCorpus.entries()`: a helper in the same file that writes three tiny corpus yaml files into a `@TempDir` (entries `test/a`, `test/b`, `test/c` with overlapping but distinct vocabularies and clearly different body lengths) and loads them via `new KdbEntryLoader().loadAll(tempDir)`. The assertion that matters is score equality, so the fixture must have entries with different token frequencies and document lengths.

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn -o -pl jipipe-core test -Dtest=KdbLexicalIndexReconstructionTest`
Expected: FAIL (compile error: `fromTokenStreams` does not exist).

- [ ] **Step 3: Implement `fromTokenStreams`**

In `KdbLexicalIndex`: extract the aggregation part of `build()` (term frequencies per document, document lengths, document frequencies, average length) into one private static helper that takes `Map<String, List<String>> documentTokens` and returns the four aggregate structures. `build()` calls it after tokenizing; the new package-private `static KdbLexicalIndex fromTokenStreams(Map<String, List<String>> documentTokens)` calls it directly. No scoring math is duplicated or changed.

- [ ] **Step 4: Run test to verify it passes**

Run: `mvn -o -pl jipipe-core test -Dtest=KdbLexicalIndexReconstructionTest`
Expected: PASS. Also run the full module suite: `mvn -o -pl jipipe-core test` (existing index tests must stay green).

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/knowledge/KdbLexicalIndex.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/knowledge/KdbLexicalIndexReconstructionTest.java
git commit -m "feat(#1412): KdbLexicalIndex reconstruction from stored token streams"
```

---

### Task 2: `KdbEntryGraph` edge list

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/knowledge/KdbEntryGraph.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/knowledge/KdbEntryGraphEdgesTest.java`

**Interfaces:**
- Produces: nested record `record StoredEdge(String source, String target, String slot)` and `public List<StoredEdge> edges()` on `KdbEntryGraph`, deterministic order (source in entry-key insertion order, then target insertion order), `slot` = the declared ENTRY_REF slot name (e.g. `crossRefs`), never the inverse label. Dangling references are excluded (same rule as the constructor).

- [ ] **Step 1: Write the failing test**

```java
package org.hkijena.jipipe.api.knowledge;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class KdbEntryGraphEdgesTest {

    @Test
    void edgesListsDeclaredRefsInDeterministicOrder() {
        // Fixture: entries a, b, c via the same construction helper style as
        // KdbLexicalIndexReconstructionTest; a declares crossRefs [b, c]
        List<KdbEntry> entries = FixtureCorpusWithRefs.entries();
        KdbEntryGraph graph = new KdbEntryGraph(entries);
        List<KdbEntryGraph.StoredEdge> edges = graph.edges();
        assertEquals(2, edges.size());
        assertEquals(new KdbEntryGraph.StoredEdge("test/a", "test/b", "crossRefs"), edges.get(0));
        assertEquals(new KdbEntryGraph.StoredEdge("test/a", "test/c", "crossRefs"), edges.get(1));
    }

    @Test
    void edgesExcludeDanglingReferences() {
        // a declares crossRefs [b, missing]; only the resolvable edge is listed
        List<KdbEntry> entries = FixtureCorpusWithRefs.entriesWithDanglingRef();
        assertEquals(0, new KdbEntryGraph(entries).edges().size());
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn -o -pl jipipe-core test -Dtest=KdbEntryGraphEdgesTest`
Expected: FAIL (compile error: `StoredEdge` / `edges()` do not exist).

- [ ] **Step 3: Implement**

In `KdbEntryGraph`: during construction, where the `outgoing` map is filled, also append `new StoredEdge(entry.getEntryKey(), target, slot.getKey())` to a private final `List<StoredEdge> edges` field; expose it via `edges()`. No traversal behavior changes.

- [ ] **Step 4: Run test to verify it passes**

Run: `mvn -o -pl jipipe-core test -Dtest=KdbEntryGraphEdgesTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/knowledge/KdbEntryGraph.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/knowledge/KdbEntryGraphEdgesTest.java
git commit -m "feat(#1412): KdbEntryGraph exposes its declared edge list"
```

---

### Task 3: `KdbRetrievalArtifact` (header, corpus hash, write/load)

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/knowledge/KdbRetrievalArtifact.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/knowledge/KdbRetrievalArtifactTest.java`

**Interfaces:**
- Consumes: `KdbEntryGraph.StoredEdge` (Task 2).
- Produces (used by Tasks 4, 5, 7, 8):
  - `public static final String FORMAT = "jipipe-kdb-index-1"`
  - `public record Header(String format, String generator, String corpusHash)`
  - `public record SnapshotEntry(String entryKey, List<String> lanes, double score)`
  - `public record SnapshotRow(String id, String query, List<SnapshotEntry> results)`
  - `public record Artifact(Header header, Map<String, List<String>> documentTokens, List<KdbEntryGraph.StoredEdge> edges, List<SnapshotRow> snapshot)`
  - `public static String computeCorpusHash(Path corpusRoot, Path curatedQueriesFile)`
  - `public static void write(Artifact artifact, Path output)` (atomic: temp file + move)
  - `public static Optional<Artifact> load(Path file)` (unknown format marker or malformed JSON: `Optional.empty()`, never an exception)
- JSON layout (exact field names, this order, pretty-printed with trailing newline):

```json
{
  "format": "jipipe-kdb-index-1",
  "generator": "bm25-k1=1.2, bm25-b=0.75, rrf-k=60.0, limit=10",
  "corpusHash": "<hex>",
  "documents": [ { "entryKey": "...", "tokens": ["..."] } ],
  "edges": [ { "source": "...", "target": "...", "slot": "crossRefs" } ],
  "snapshot": [ { "id": "...", "query": "...", "results": [ { "entryKey": "...", "lanes": ["lexical", "relation"], "score": 0.032 } ] } ]
}
```

- [ ] **Step 1: Write the failing tests**

```java
package org.hkijena.jipipe.api.knowledge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class KdbRetrievalArtifactTest {

    @TempDir
    Path dir;

    @Test
    void corpusHashCoversOnlyYamlAndCuratedFile() throws Exception {
        Path corpus = Files.createDirectories(dir.resolve("entries"));
        Files.writeString(corpus.resolve("a.yaml"), "kind: pattern\n");
        Files.writeString(corpus.resolve("b.yaml"), "kind: pattern\n");
        Files.writeString(corpus.resolve("README.txt"), "prose");
        Files.writeString(corpus.resolve("a.yaml~"), "editor backup");
        Path curated = Files.writeString(dir.resolve("curated-queries.json"), "[]");
        String hash = KdbRetrievalArtifact.computeCorpusHash(corpus, curated);
        assertEquals(hash, KdbRetrievalArtifact.computeCorpusHash(corpus, curated),
                "hash must be deterministic");
        Files.writeString(corpus.resolve("c.yaml"), "kind: pattern\n");
        assertNotEquals(hash, KdbRetrievalArtifact.computeCorpusHash(corpus, curated),
                "a new yaml must change the hash");
        Files.writeString(curated, "[{\"id\":\"x\"}]");
        assertNotEquals(hash, KdbRetrievalArtifact.computeCorpusHash(corpus, curated),
                "a curated file edit must change the hash");
        // README and backup edits must NOT change the hash: recompute after
        // editing them and compare against the two-yaml hash
        // (recreate state: delete c.yaml, restore curated)
    }

    @Test
    void corpusHashFailsClosedOnEmptyCorpus() throws Exception {
        Path corpus = Files.createDirectories(dir.resolve("empty"));
        Path curated = Files.writeString(dir.resolve("curated-queries.json"), "[]");
        assertThrows(IllegalStateException.class,
                () -> KdbRetrievalArtifact.computeCorpusHash(corpus, curated));
    }

    @Test
    void writeAndLoadRoundTripPreservesEverything() throws Exception {
        KdbRetrievalArtifact.Artifact artifact = new KdbRetrievalArtifact.Artifact(
                new KdbRetrievalArtifact.Header(KdbRetrievalArtifact.FORMAT, "test", "abc"),
                new LinkedHashMap<>(Map.of("test/a", List.of("alpha", "beta"))),
                List.of(new KdbEntryGraph.StoredEdge("test/a", "test/b", "crossRefs")),
                List.of(new KdbRetrievalArtifact.SnapshotRow("q", "alpha",
                        List.of(new KdbRetrievalArtifact.SnapshotEntry("test/a",
                                List.of("lexical", "relation"), 0.03200204813108039)))));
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
        KdbRetrievalArtifact.Artifact artifact = /* same as round-trip test */;
        Path out1 = dir.resolve("one.json");
        Path out2 = dir.resolve("two.json");
        KdbRetrievalArtifact.write(artifact, out1);
        KdbRetrievalArtifact.write(artifact, out2);
        assertEquals(Files.readString(out1), Files.readString(out2));
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn -o -pl jipipe-core test -Dtest=KdbRetrievalArtifactTest`
Expected: FAIL (compile error: class does not exist).

- [ ] **Step 3: Implement `KdbRetrievalArtifact`**

Build JSON exclusively through Jackson `ObjectNode`/`ArrayNode` with the fields in the documented order (deterministic output, exact double round-trip via Jackson's double writer). `computeCorpusHash`: walk `corpusRoot` collecting `*.yaml` files (relative paths with `/` separators, sorted), prepend the curated file as relative path `curated-queries.json`, SHA-256 over `path + '\0' + bytes` per file in that order; empty yaml set throws `IllegalStateException`. `load` reads the tree, validates `format` equals `FORMAT` (else empty), and extracts the three body sections; any structural surprise returns empty.

- [ ] **Step 4: Run tests to verify they pass**

Run: `mvn -o -pl jipipe-core test -Dtest=KdbRetrievalArtifactTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/knowledge/KdbRetrievalArtifact.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/knowledge/KdbRetrievalArtifactTest.java
git commit -m "feat(#1412): KDB retrieval artifact model, corpus hash, and JSON round-trip"
```

---

### Task 4: `KdbCuratedQueries` model and loader

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/knowledge/KdbCuratedQueries.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/knowledge/KdbCuratedQueriesTest.java`

**Interfaces:**
- Produces (used by Tasks 5, 6, 7, 8):
  - `public record KdbCuratedQuery(String id, String query, String rationale, String find, List<String> mustContain, List<String> mustNotContain, boolean expectEmpty)` (`find` null when absent; lists never null, empty by default)
  - `public static List<KdbCuratedQuery> load(Path file)` (Jackson tree, unknown fields ignored)
  - `public static List<KdbCuratedQuery> loadResource(String classpathLocation)` (for `/org/hkijena/jipipe/ai/kdb/curated-queries.json`)
  - `public static List<String> structuralProblems(List<KdbCuratedQuery> queries, Set<String> entryKeys)` (empty = valid): unique non-empty ids, non-empty query and rationale, `find`/`mustContain`/`mustNotContain` keys all present in `entryKeys`

- [ ] **Step 1: Write the failing test**

```java
package org.hkijena.jipipe.api.knowledge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class KdbCuratedQueriesTest {

    @Test
    void loadsRecordsWithAllFields(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("q.json"), """
            [
              {"id": "exact-lookup", "query": "test/some-entry", "rationale": "r",
               "find": "test/some-entry"},
              {"id": "concept", "query": "alpha beta", "rationale": "r",
               "mustContain": ["test/a"], "mustNotContain": ["test/b"]},
              {"id": "empty-case", "query": "xyzzy", "rationale": "r", "expectEmpty": true}
            ]
            """);
        List<KdbCuratedQueries.KdbCuratedQuery> queries = KdbCuratedQueries.load(file);
        assertEquals(3, queries.size());
        assertEquals("test/some-entry", queries.get(0).find());
        assertTrue(queries.get(1).mustNotContain().contains("test/b"));
        assertTrue(queries.get(0).mustContain().isEmpty());
        assertTrue(queries.get(2).expectEmpty());
    }

    @Test
    void structuralProblemsDetectDuplicatesAndUnknownKeys() {
        List<KdbCuratedQueries.KdbCuratedQuery> queries = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("dup", "a", "r", null, List.of(), List.of(), false),
                new KdbCuratedQueries.KdbCuratedQuery("dup", "b", "r", "test/missing", List.of(), List.of(), false));
        List<String> problems = KdbCuratedQueries.structuralProblems(
                queries, Set.of("test/a", "test/b"));
        assertFalse(problems.isEmpty());
        assertTrue(problems.stream().anyMatch(p -> p.contains("dup")));
        assertTrue(problems.stream().anyMatch(p -> p.contains("test/missing")));
    }

    @Test
    void packagedResourceLoadsAndValidatesAgainstPackagedCorpus() {
        List<KdbCuratedQueries.KdbCuratedQuery> queries = KdbCuratedQueries.loadResource(
                "/org/hkijena/jipipe/ai/kdb/curated-queries.json");
        assertEquals(15, queries.size());
        Set<String> keys = new HashSet<>();
        new KdbEntryLoader().loadAll(KnowledgeService.packagedCorpusRoot())
                .getEntries().forEach(e -> keys.add(e.getEntryKey()));
        assertTrue(KdbCuratedQueries.structuralProblems(queries, keys).isEmpty(),
                "the committed curated file must be structurally valid against the packaged corpus");
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn -o -pl jipipe-core test -Dtest=KdbCuratedQueriesTest`
Expected: FAIL (compile error: class does not exist; the packaged resource does not exist yet).

- [ ] **Step 3: Implement the loader**

`KdbCuratedQueries` per the interface. Jackson tree parsing (`readTree`), unknown fields ignored by construction.

- [ ] **Step 4: Create the committed curated file**

Create `jipipe-core/src/main/resources/org/hkijena/jipipe/ai/kdb/curated-queries.json` with the 15 migrated golden queries. Copy every `rationale` string verbatim from `jipipe-launcher/src/test/java/org/hkijena/jipipe/api/knowledge/KdbRelevanceGoldenTest.java` (that file is deleted in Task 6; do this before deleting it). The classification per record:

| id | query | find (binary) | best-effort observations |
|---|---|---|---|
| node-id-iterative-threshold | `threshold-iterative-by-roi-statistics-2d` | `bioimage-analysis/patterns/novel-algorithm-patterns` | - |
| node-id-trackmate-measure | `trackmate-measure-tracks` | `bioimage-analysis/patterns/trackmate-tracking` | - |
| alias-trackmate | `trackmate` | `bioimage-analysis/patterns/trackmate-tracking` | - |
| alias-z-stack | `z-stack` | `bioimage-analysis/patterns/z-stack-and-3d` | - |
| concept-otsu | `otsu bimodal histogram` | - | mustContain: segmentation, count-cells-2d-fluorescence, choosing-segmentation, z-stack-and-3d, cellpose-segmentation, measurement (all with their `bioimage-analysis/patterns/` or `bioimage-analysis/decision-trees/` prefix as in the old test) |
| concept-volumetric | `sphericity volume voxels isotropic` | - | mustContain: z-stack-and-3d, segmentation |
| concept-screening | `multi-well plate screening z-prime` | - | mustContain: high-content-screening, measurement |
| concept-annotation-management | `rename annotations folder` | - | mustContain: import-split-annotate, common-workflow-outline, annotations-and-batch-processing, building-in-stages, measurement, high-content-screening |
| error-rename-annotation | `error:rename-annotation` | `bioimage-analysis/patterns/import-split-annotate` | - |
| error-trackmate | `error:trackmate-tracking` | `bioimage-analysis/patterns/trackmate-tracking` | - |
| cross-domain-segment-then-track | `cellpose tracking time-lapse pre-segmented` | - | mustContain: the 10 keys of the old pin |
| cross-domain-measure-and-export | `export measured intensities results` | - | mustContain: the 6 keys of the old pin |
| relation-colocalization | `colocalization pearson manders coefficients` | - | mustContain: measurement, high-content-screening, novel-algorithm-patterns, segmentation |
| relation-training | `epochs ground truth fine-tuning` | - | mustContain: cellpose-training, cellpose-segmentation |
| expected-empty | `mendelian inheritance` | - | expectEmpty: true |

Use the old test's exact key spellings (the `patternKey`/`treeKey`/`conceptKey` helpers show the prefixes).

- [ ] **Step 5: Run tests to verify they pass**

Run: `mvn -o -pl jipipe-core test -Dtest=KdbCuratedQueriesTest`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/knowledge/KdbCuratedQueries.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/knowledge/KdbCuratedQueriesTest.java \
        jipipe-core/src/main/resources/org/hkijena/jipipe/ai/kdb/curated-queries.json
git commit -m "feat(#1412): curated KDB queries move to a committed source file"
```

---

### Task 5: Generator with binary check, atomic write, and read-back verification

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/knowledge/KdbRetrievalArtifactGenerator.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/knowledge/KdbRetrievalArtifactGeneratorTest.java`

**Interfaces:**
- Consumes: Tasks 1-4.
- Produces (used by Tasks 7, 8):
  - `public static final int SNAPSHOT_LIMIT = 10`
  - `public static KnowledgeService buildTwoLaneService(List<KdbEntry> entries)` (loads nothing itself: `new KnowledgeService(entries)`; exists so the generator and tests share one construction path)
  - `public static KdbRetrievalArtifact.Artifact generate(List<KdbEntry> entries, List<KdbCuratedQueries.KdbCuratedQuery> curatedQueries, String generator)` (builds index + graph + two-lane service, tokenizes every entry via the same tokenization `KdbLexicalIndex` uses, runs every curated query through `searchKnowledge(query, null, null, SNAPSHOT_LIMIT)`, builds the snapshot rows)
  - `public static List<String> binaryViolations(List<KdbCuratedQueries.KdbCuratedQuery> curatedQueries, KnowledgeService service)` (for each query with a `find` key: the key must be within `searchKnowledge(query, null, null, SNAPSHOT_LIMIT)` results; returns one human-readable line per violation: query id, expected key, actual keys)
  - `public static void writeVerified(KdbRetrievalArtifact.Artifact artifact, Path output, List<KdbEntry> entries, List<KdbCuratedQueries.KdbCuratedQuery> curatedQueries)` (write, then read back and compare header, document token sets, edge list, and EVERY snapshot row (the corpus is small; no sampling); on any mismatch delete the output file and throw `IllegalStateException`)
  - `public static void printObservations(List<KdbCuratedQueries.KdbCuratedQuery> curatedQueries, KnowledgeService service, PrintStream out)` (for each query: the full result list; for observation records, state whether `mustContain`/`mustNotContain`/`expectEmpty` held - printed, never thrown)

- [ ] **Step 1: Write the failing tests**

```java
package org.hkijena.jipipe.api.knowledge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class KdbRetrievalArtifactGeneratorTest {

    // fixture: the same @TempDir yaml helper style as Task 1, entries
    // test/a (body mentions alpha twice), test/b (crossRefs test/a),
    // test/c (unrelated vocabulary)

    @Test
    void binaryViolationsReportMissingFindTargets() {
        List<KdbEntry> entries = loadFixture();
        KnowledgeService service = KdbRetrievalArtifactGenerator.buildTwoLaneService(entries);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("ok", "alpha", "r",
                        "test/a", List.of(), List.of(), false),
                new KdbCuratedQueries.KdbCuratedQuery("broken", "alpha", "r",
                        "test/missing-entry", List.of(), List.of(), false));
        List<String> violations = KdbRetrievalArtifactGenerator.binaryViolations(curated, service);
        assertEquals(1, violations.size());
        assertTrue(violations.get(0).contains("broken"));
        assertTrue(violations.get(0).contains("test/missing-entry"));
    }

    @Test
    void generateProducesSnapshotForEveryCuratedQueryAndIsDeterministic() {
        List<KdbEntry> entries = loadFixture();
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("q1", "alpha", "r",
                        "test/a", List.of(), List.of(), false),
                new KdbCuratedQueries.KdbCuratedQuery("q2", "unrelated-xyz", "r",
                        null, List.of(), List.of(), true));
        KdbRetrievalArtifact.Artifact one = KdbRetrievalArtifactGenerator.generate(
                entries, curated, "test");
        KdbRetrievalArtifact.Artifact two = KdbRetrievalArtifactGenerator.generate(
                entries, curated, "test");
        assertEquals(one, two);
        assertEquals(2, one.snapshot().size());
        assertEquals("test/a", one.snapshot().get(0).results().get(0).entryKey());
        // q2 matches nothing: empty result row
        assertTrue(one.snapshot().get(1).results().isEmpty());
    }

    @Test
    void writeVerifiedRemovesOutputOnTamperedReadBack(@TempDir Path dir) throws Exception {
        List<KdbEntry> entries = loadFixture();
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("q1", "alpha", "r",
                        "test/a", List.of(), List.of(), false));
        KdbRetrievalArtifact.Artifact good = KdbRetrievalArtifactGenerator.generate(
                entries, curated, "test");
        Path output = dir.resolve("kdb-index.json");
        KdbRetrievalArtifact.write(good, output);
        // place a different artifact at the output, then verify: the read-back
        // must detect the mismatch against the in-memory state, delete the
        // file, and throw
        KdbRetrievalArtifact.Artifact tampered = new KdbRetrievalArtifact.Artifact(
                good.header(), good.documentTokens(), good.edges(),
                List.of(new KdbRetrievalArtifact.SnapshotRow("q1", "alpha",
                        List.of(new KdbRetrievalArtifact.SnapshotEntry("test/c",
                                List.of("lexical"), 0.5)))));
        KdbRetrievalArtifact.write(tampered, output);
        assertThrows(IllegalStateException.class,
                () -> KdbRetrievalArtifactGenerator.writeVerified(tampered, output, entries, curated));
        assertTrue(Files.notExists(output), "a failed verification must remove the output");
    }
}
```

Write the three tests out fully in the style of Task 3 (fixture corpus + curated records inline; no packaged-corpus dependency).

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn -o -pl jipipe-core test -Dtest=KdbRetrievalArtifactGeneratorTest`
Expected: FAIL (compile error: class does not exist).

- [ ] **Step 3: Implement the generator**

Per the interface. Tokenization for `documents` reuses the exact entry tokenization `KdbLexicalIndex` applies (`documentTokens` is package-private; the generator is in the same package). The `generator` header string is built from the live constants: `"bm25-k1=" + KdbLexicalIndex.K1 + ", bm25-b=" + KdbLexicalIndex.B + ", rrf-k=" + KnowledgeService.RRF_K + ", limit=" + SNAPSHOT_LIMIT`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `mvn -o -pl jipipe-core test -Dtest=KdbRetrievalArtifactGeneratorTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/knowledge/KdbRetrievalArtifactGenerator.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/knowledge/KdbRetrievalArtifactGeneratorTest.java
git commit -m "feat(#1412): KDB artifact generator with binary check and read-back verification"
```

---

### Task 6: Golden contract tests replace `KdbRelevanceGoldenTest`

**Files:**
- Create: `jipipe-core/src/test/java/org/hkijena/jipipe/api/knowledge/KdbGoldenContractTest.java`
- Delete: `jipipe-launcher/src/test/java/org/hkijena/jipipe/api/knowledge/KdbRelevanceGoldenTest.java`
- Keep: `jipipe-launcher/src/test/java/org/hkijena/jipipe/api/knowledge/KdbProductionCorpus.java` (`KdbCorpusIntegrityTest` still uses it)

**Interfaces:**
- Consumes: Tasks 4-5.

- [ ] **Step 1: Write the new test class**

```java
package org.hkijena.jipipe.api.knowledge;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The golden contract (design 2026-12-10): binary findability only. For an
 * entity with a name, a check fails only when the exact name or exact id does
 * not yield that entity within the result set. Everything else is a
 * best-effort observation: evaluated and printed, never failing.
 */
class KdbGoldenContractTest {

    private static List<KdbEntry> entries() {
        return new KdbEntryLoader().loadAll(KnowledgeService.packagedCorpusRoot()).getEntries();
    }

    private static KnowledgeService service() {
        return KdbRetrievalArtifactGenerator.buildTwoLaneService(entries());
    }

    @Test
    void curatedBinaryFindabilityHolds() {
        List<KdbCuratedQueries.KdbCuratedQuery> curated = KdbCuratedQueries.loadResource(
                "/org/hkijena/jipipe/ai/kdb/curated-queries.json");
        KnowledgeService service = service();
        KdbRetrievalArtifactGenerator.printObservations(curated, service, System.out);
        List<String> violations = KdbRetrievalArtifactGenerator.binaryViolations(curated, service);
        assertTrue(violations.isEmpty(), String.join("\n", violations));
    }

    @Test
    void everyEntryIsFoundByItsExactTitle() {
        KnowledgeService service = service();
        List<String> failures = new ArrayList<>();
        for (KdbEntry entry : entries()) {
            List<KnowledgeResult> results = service.searchKnowledge(
                    entry.getTitle(), null, null, 10);
            boolean found = results.stream().anyMatch(r -> r.entryKey().equals(entry.getEntryKey()));
            if (!found) {
                failures.add(entry.getEntryKey() + " (title \"" + entry.getTitle()
                        + "\") not within the top 10 results for its exact title; got: "
                        + results.stream().map(KnowledgeResult::entryKey).toList());
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }
}
```

- [ ] **Step 2: Run the new tests**

Run: `mvn -o -pl jipipe-core test -Dtest=KdbGoldenContractTest`
Expected: PASS. If `everyEntryIsFoundByItsExactTitle` fails for an entry, STOP and report the entry and its result list; do not weaken the check.

- [ ] **Step 3: Delete the old golden test and verify nothing references it**

```bash
git rm jipipe-launcher/src/test/java/org/hkijena/jipipe/api/knowledge/KdbRelevanceGoldenTest.java
grep -rn "KdbRelevanceGoldenTest" jipipe-launcher/src jipipe-core/src || true
```

Expected: no remaining references (`KdbProductionCorpus` stays).

- [ ] **Step 4: Run both modules' suites**

Run: `mvn -o -pl jipipe-core,jipipe-launcher -am test`
Expected: PASS (the launcher loses one test class; the integrity tests stay green).

- [ ] **Step 5: Commit**

```bash
git add -A jipipe-core/src/test jipipe-launcher/src/test
git commit -m "feat(#1412): golden contract becomes binary findability; exact-set pins retire"
```

---

### Task 7: `KnowledgeService` serves the artifact when the bundle carries it

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/knowledge/KnowledgeService.java` (artifact serving, four-argument constructor, unpack prefix)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/knowledge/KnowledgeServiceArtifactServingTest.java`

**Interfaces:**
- Consumes: Tasks 1-5.
- Produces: package-private constructor `KnowledgeService(List<KdbEntry> entries, KdbLexicalIndex lexicalIndex, KdbEntryGraph graph, KdbVectorLane vectorLane)`; package-private static `Optional<Path> bundleArtifactPath()` (resolves `EmbeddingModelBundle.resolveBundleDir()` + `kdb-index.json`, empty when no bundle or no file).

- [ ] **Step 1: Write the failing tests**

```java
package org.hkijena.jipipe.api.knowledge;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class KnowledgeServiceArtifactServingTest {

    @Test
    void artifactServedStateEqualsLiveBuiltState() {
        // fixture corpus; artifact = generate(...); index = fromTokenStreams(
        //   artifact.documentTokens()); graph = new KdbEntryGraph(entries)
        // serviceFromArtifact = new KnowledgeService(entries, index, graph, null)
        // liveBuilt = new KnowledgeService(entries)
        // for a set of queries incl. one curated binary query:
        // assertIterableEquals(liveBuilt.searchKnowledge(...), serviceFromArtifact.searchKnowledge(...))
    }

    @Test
    void artifactStateGovernsWhenItDiffersFromTheCorpus() {
        // craft an artifact whose documentTokens omit a token that the corpus
        // entries contain, but whose corpusHash matches the corpus (the hash
        // field is set, not computed): a query hitting only that token must
        // return NOTHING from the artifact-served service while the live-built
        // service returns results - proving the artifact governs
    }

    @Test
    void bundleArtifactPathIsEmptyWithoutABundle() {
        // in the test environment no embedding bundle is configured:
        // assertTrue(KnowledgeService.bundleArtifactPath().isEmpty())
        // (guard with an assumption if a bundle is configured on the machine)
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn -o -pl jipipe-core test -Dtest=KnowledgeServiceArtifactServingTest`
Expected: FAIL (compile error: the four-argument constructor does not exist).

- [ ] **Step 3: Implement**

1. New package-private constructor assigning the given index and graph (everything else as today). The existing constructors delegate with `KdbLexicalIndex.build(entries)` / `new KdbEntryGraph(entries)`.
2. `createPackagedService()` artifact path: resolve `bundleArtifactPath()`; when present, `KdbRetrievalArtifact.load` + `computeCorpusHash(packagedCorpusRoot(), curatedFile)` where the curated file is resolved as a sibling of the corpus root's parent (`corpusRoot.resolveSibling("curated-queries.json")`); on hash match AND stored edges equal to `new KdbEntryGraph(entries).edges()`: serve `new KnowledgeService(entries, KdbLexicalIndex.fromTokenStreams(artifact.documentTokens()), graph, packagedVectorLane(entries))`. On mismatch: one SLF4J warning ("KDB bundle artifact does not match the packaged corpus; serving a live rebuild") and fall through to the live build. On absent artifact: live build silently (the normal dev path).
3. Unpack prefix: change `unpackPackagedCorpus` from prefix `/org/hkijena/jipipe/ai/kdb/entries/` to `/org/hkijena/jipipe/ai/kdb/` and return `tempRoot.resolve("entries")`, so the sibling `curated-queries.json` is unpacked too and hashable as a file inside jars. `packagedCorpusRoot()` keeps returning the entries root.

- [ ] **Step 4: Run tests to verify they pass**

Run: `mvn -o -pl jipipe-core test -Dtest=KnowledgeServiceArtifactServingTest` then the full module suite `mvn -o -pl jipipe-core test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/knowledge/KnowledgeService.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/knowledge/KnowledgeServiceArtifactServingTest.java
git commit -m "feat(#1412): KnowledgeService serves the bundle artifact when its corpus hash matches"
```

---

### Task 8: `build-embedding-db --kdb-index-output`

**Files:**
- Modify: `jipipe-launcher/src/main/java/org/hkijena/jipipe/launcher/commands/BuildEmbeddingDbCommand.java`
- Modify: `jipipe-launcher/src/main/java/org/hkijena/jipipe/launcher/commands/HelpCommand.java` (flag documentation, if flags are listed there)

**Interfaces:**
- Consumes: Task 5 (`KdbRetrievalArtifactGenerator`), Task 4 (`KdbCuratedQueries.loadResource`), Task 7 (`KnowledgeService.packagedCorpusRoot()`).
- Produces: `--kdb-index-output <path>`: after the JEMB write and read-back succeed, load the packaged corpus + curated resource, `KdbRetrievalArtifactGenerator.generate(...)` with `generator` from the same constants, run `binaryViolations` (any violation: print them, do not write, exit 1), `writeVerified(...)`; on generator/read-back failure: print, remove the partial `kdb-index-output` file, exit 1. Without the flag: behavior unchanged.

- [ ] **Step 1: Implement the flag**

Parse the option in the existing argument handling. The generation branch runs after the JEMB verification block, before the success report. All failures follow the command's existing fail-closed pattern (report + exit 1; the JEMB is left as written only if IT verified - a KDB failure after a successful JEMB write still exits 1 so the packaging step fails).

- [ ] **Step 2: Verify the module still builds and its tests pass**

Run: `mvn -o -pl jipipe-launcher -am test`
Expected: PASS (existing `JembFormatRoundTripTest` and the launcher gates stay green; the flag is exercised end-to-end by the packaging step in Task 9).

- [ ] **Step 3: Smoke the flag through the launcher**

If the embedding bundle is available on this machine (check `EmbeddingModelBundle.resolveBundleDir()`'s configured location): run the launcher with `--headless build-embedding-db --model <bundle>/onnx/model.onnx --tokenizer <bundle>/tokenizer.json --output /tmp/opencode/embeddings-smoke.db --kdb-index-output /tmp/opencode/kdb-index-smoke.json`, then verify: `test -f /tmp/opencode/kdb-index-smoke.json && head -c 200 /tmp/opencode/kdb-index-smoke.json`.

Without a bundle: run with a bogus model path and the flag; it must exit 1 and leave no `kdb-index-smoke.json` behind. Confirm `--help` lists `--kdb-index-output`. Record exactly what was run and its output in the commit message body.

- [ ] **Step 4: Commit**

```bash
git add jipipe-launcher/src/main/java/org/hkijena/jipipe/launcher/commands/BuildEmbeddingDbCommand.java \
        jipipe-launcher/src/main/java/org/hkijena/jipipe/launcher/commands/HelpCommand.java
git commit -m "feat(#1412): build-embedding-db writes the KDB retrieval artifact (--kdb-index-output)"
```

---

### Task 9: Packaging step writes the artifact into the bundle

**Correction (2026-12-12):** this task originally targeted `scripts/step3-build-packages.sh` in the
`jipipe-distribution-files` repository. That repository is retired as a build path since #1374:
packaging logic is ported one-to-one into `dist/build-distribution.sh` in this repository, and the
build inputs come from the GitLab generic package registry. The change below lands there instead;
the retired repository must not receive packaging-logic changes.

**Files:**
- Modify (this repository): `dist/build-distribution.sh`, the Linux-leg embedding section (both `build-embedding-db` invocations, the direct one and the `xvfb-run` fallback) plus the fail-closed cleanup

**Interfaces:**
- Consumes: Task 8's `--kdb-index-output` flag (requires this repo's launcher jar inside the assembled package).
- Produces: `$EMBEDDING_DIR/kdb-index.json` generated through the packaged launcher before the bundle is copied into the package layouts (the existing `cp -r "$EMBEDDING_DIR" "$PACKAGE_DIR/embedding-model-bundle"` line picks it up unchanged).

- [ ] **Step 1: Edit both invocations and the fail-closed cleanup**

Append ` --kdb-index-output "$EMBEDDING_DIR/kdb-index.json"` to both `build-embedding-db` command lines. The existing `|| EMBEDDING_DB_RC=1` failure handling covers the new failure modes (exit 1 from the KDB branch fails the step). Extend the fail-closed branch so it also removes `kdb-index.json` and `kdb-index.json.tmp`, and update its warning message.

- [ ] **Step 2: Verify the edit**

Run: `grep -n "kdb-index-output" dist/build-distribution.sh`
Expected: exactly 2 lines, both within the `build-embedding-db` invocations, plus the cleanup line.

- [ ] **Step 3: Commit in this repository**

```bash
git add dist/build-distribution.sh
git commit -m "fix(#1412): packaging regenerates the KDB retrieval artifact into the embedding bundle"
```

---

## Verification (whole plan)

- [ ] `mvn -o clean test` on the full reactor passes (jipipe-core and jipipe-launcher carry all new tests).
- [ ] `git grep KdbRelevanceGoldenTest` returns nothing.
- [ ] The curated file's 6 binary queries and the exact-title loop pass; the observation report prints in the test output.
- [ ] The distribution repo commit exists on its own branch with both invocations updated.

Phase 2 (annotations, registry gates, node-search exact-name gate, golden-set reclassification) gets its own design and plan after this lands.
