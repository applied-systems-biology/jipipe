# KDB retrieval artifact and the golden contract (design)

- Date: 2026-12-10, revised same day (package-time generation, embedding-model-bundle
  pattern)
- Status: draft for approval
- Related: #1383 (KDB revival, design spec 2026-11-20), #1410 (embedding DB
  regeneration, rulings of 2026-11-27), #1408 (node search golden set), #1243 (MR that
  exposed the failure, job 13977)

## Intent and why

The KDB golden relevance test (`KdbRelevanceGoldenTest`) and parts of the node search
gating re-derive corpus-global statistics at test time from whatever the corpus or
registry contains at that moment, and assert exact outcomes. Any addition, even a
well-written one, is therefore a breaking event:

- Job 13977 (MR !281): adding one KDB corpus entry
  (`bioimage-analysis/patterns/pytorch-image-classification.yaml`) shifted the BM25
  statistics of the whole corpus (document count, document frequencies of shared
  tokens, average document length) and entered the pinned result set of the query
  "rename annotations folder" through two channels: a lexical match on the generic
  token "folder", and the bidirectional one-hop relation expansion (the entry declares
  a crossRef to `core-semantics/concepts/annotations-and-batch-processing`, which
  matches the query lexically). The exact-set pin failed. The branch pipeline was
  green before that commit and red after it, twice, with the identical single test
  failure.
- Node search: the description quality gate carries a hand-maintained scope list that
  needed an amendment when the generated TrackMate factory wrappers appeared (commit
  a00bbf0b08); the golden-set window pins needed follow-up adjustment commits
  (fcc21bd8d3, 4bf2b9ca9a); the merged-ranking harness over the golden set was made
  report-only because it drifts. The scorer builds corpus DF/IDF over the live
  registry (`JIPipeEnhancedNodeDatabaseSearch`, "Build candidate views + corpus
  DF/IDF"), so every registered node, including third-party generated ones, moves the
  whole ranking.

The maintenance policy that grew around this ("adjust entries, never the pinned
expectations") turns every corpus or registry addition into hand-edits in several
places. The pins are the symptom; the root is that retrieval behavior is recomputed
from moving inputs and asserted exactly.

The embedding side already solved this class of problem for its own data: per-entry
vectors are content-hash keyed artifacts, a headless command (`build-embedding-db`)
generates them, and the distribution pipeline regenerates them after assembly through
the packaged launcher, shipping the result as a bundle file in the final package
(rulings of 2026-11-27). This design applies the same shape to the lexical/retrieval
side.

## Goal

Adding a corpus entry is one edit to one yaml file. Adding a node carries one
declaration of the queries that must find it. Nothing else in the repository
changes: no pins, no artifact commits, no regeneration steps. CI generates the
derived retrieval state at package time from the exact packaged bytes and verifies
the declared contract - and that every node declares one - against both node search
and KDB retrieval.

## Non-goals

- No change to the vector lane's existing flow: `--kdb-output` pre-computed vectors,
  the JEMB node database, and the post-assembly regeneration through the packaged
  launcher stay exactly as they are (#1410).
- No runtime embedding computation and no model dependency in the new artifact path.
- The node search expectation rework (golden-set windows, description-gate scope
  list) is phase 2 with its own design; this document names it but does not design it.
- The application never writes to the repository or the source tree at runtime.

## Anti-goals

- A test suite that only checks generated content against itself. The uniform
  failure rule below (exact name must yield the named entity) is what keeps "we get
  the right results" as an executed contract, without gating best-effort quality.
- A committed generated artifact. Generating it requires the built jipipe, and at
  that point it is already packaged into jars; a repo-committed artifact would
  reintroduce a "did the right version get regenerated and committed?" sync question
  that the embedding-model-bundle already solved by generating after assembly
  (user correction, 2026-12-10).

## Constraints

- The lexical and relation path is pure Java (verified: `KdbEntryLoader` is Jackson
  YAML over NIO; `KdbLexicalIndex` and `KdbEntryGraph` are plain Java). The index
  rebuilds in memory in milliseconds; nothing in the artifact path needs a model or
  the packaged environment.
- The KDB corpus is registry-independent by design (`KdbRenderer` resolves raw node
  ids; the corpus never touches the node registry). The curated queries are
  corpus-internal: node-id and error-string forms match against entry text, not the
  live registry.
- Generation is fail-closed with read-back verification, the `BuildEmbeddingDbCommand`
  pattern: any inconsistency aborts with exit code 1 and removes the written output.
- Artifact format is JSON, human-reviewable, with a format version in the header.
- Stable string literal IDs everywhere something is persisted.
- The packaging integration point already exists: `step3-build-packages.sh` in the
  distribution repository stages `embedding-model-bundle/`, runs the packaged
  launcher (`--headless build-embedding-db ...`) against the assembled package,
  writes `embeddings.db` into the bundle, and copies the bundle into every package
  layout.

## Approaches considered

1. **Status quo plus pin updates on every growth** (today). Rejected: the churn is
   the problem being solved.
2. **Repo-committed artifact, regenerated by a dev command** (first draft of this
   design). Rejected after the user correction: generation needs the built jipipe,
   so the artifact's natural home is the packaging pipeline, not the source tree; a
   committed copy adds a sync obligation (freshness gate, forgotten-regeneration
   failures) that buys nothing over package-time generation.
3. **Package-time generation, bundle-file shipping (embedding-model-bundle pattern);
   package-time artifact governs runtime** (picked, user decisions 2026-12-10). The
   corpus yaml plus a committed curated-queries file are the sources; CI generates
   the artifact from the exact packaged bytes after assembly and ships it in the
   bundle; the runtime serves the artifact state when present and rebuilds in memory
   otherwise; the failure rule is the uniform binary findability check (exact name
   or exact id must yield the entity), with every richer assertion recorded as a
   best-effort observation and re-verified against the packaged artifact before
   shipping.

## The design

### Sources (committed)

- The corpus: `jipipe-core/src/main/resources/org/hkijena/jipipe/ai/kdb/entries/**`
  (unchanged).
The curated layer splits by **who owns the fact**, using the existing
repeatable-annotation plus registry-gate pattern (`@JIPipeNodeSuccessor` with
`NodeSuccessorRegistryTest`, `@JIPipeNodeTaxonomyFamilyStepAnnotation`):

- **Node-level "findable" declarations** (new annotation, on the node class):
  every in-scope node class declares at least one query under which it must be
  findable - "this node must be findable through these queries". The annotation is
  repeatable and carries the query text, the rationale, and the optional precision
  assertions (`mustNotContain`, `expectEmpty`). The launcher registry gate reads it
  from the live registry: every in-scope node has at least one declaration (fail
  when a node is missing), and every declared query passes the query-quality checks
  (non-empty and written in user terms, not the node id verbatim; a registered
  expected node id; a rationale). This is the completeness property: a new node
  cannot ship without a query that would find it.
- **Corpus-level queries** (no node of their own, the error-string failure modes,
  the expected-empty case): stay in a committed
  `org/hkijena/jipipe/ai/kdb/curated-queries.json`, same record shape, same
  assertions, for the oikb failure modes that are about the corpus and not about a
  single node's discoverability.

The **executed assertions** for both sources follow the uniform failure rule (see
"Golden contract"): a declaration's query must return the declaring node within the
result set - a genuine search failure if it does not. Everything beyond that (top
windows, relation reachability, precision sets) is a best-effort observation:
measured, printed, and diffable between releases, never failing a build. That
replaces "curated queries as a flat test fixture" with a declaration that travels
with the code it describes, and makes the "new node without a query" case a
registry-gate failure instead of a silent trade-off.

The 15 existing golden queries migrate: the ones phrased around a node id (exact
lookups, aliases, error strings) become declarations on that node; the pure concept
and cross-domain queries and the expected-empty query stay corpus-level. Their
`mustContain`/`mustNotContain`/`expectEmpty` records become best-effort observations
under the uniform failure rule.

### The artifact (generated, never committed)

One file, generated at package time and shipped as a bundle file:

```
<package>/embedding-model-bundle/kdb-index.json
```

The embedding-model-bundle already carries the KDB vector files
(`kdb-embeddings/<hash>.bin`) next to the model and tokenizer, so it is already a
retrieval bundle in substance; the directory name stays unchanged for compatibility.

Header (all fields mandatory):

- `format`: `"jipipe-kdb-index-1"` (stable string literal; a loader that does not
  know the marker ignores the file and rebuilds, it never guesses)
- `generator`: a deterministic summary of the scoring constants the artifact was
  built with (BM25 K1 and B, RRF K, the result limit), for diff diagnostics
- `corpusHash`: SHA-256 over a canonical serialization of the parsed corpus state
  (the loaded entries) plus the parsed curated queries. Defined over parsed state, not
  over file bytes (ruling 2026-12-10: the generator verifies its own output on disk
  against a state regenerated from the same entries and curated records, so the hash
  must be derivable from parsed state alone; it detects every change that can alter
  retrieval behavior and is intentionally insensitive to yaml comments, whitespace,
  and README edits). Both the generator and the runtime use this one definition.

Body:

- the lexical index state: per document token streams (the tokenization output per
  entry key); the index is reconstructed from them through a package-private
  `KdbLexicalIndex` factory so `build()` remains the single scoring truth
- the relation graph edges: every ENTRY_REF edge with its label (the runtime rebuilds
  the graph object from the loaded entries; the edge list is stored for review value
  and verified by the consistency check)
- the behavior snapshot: for every curated query, the ordered result list (entry
  key, lanes in a fixed canonical order, fused score as exact double round-trip)
  exactly as a two-lane service returns it, deterministically ordered by score
  descending then entry key ascending. The snapshot stores the first
  `SNAPSHOT_LIMIT` (10) results per query as the frozen display record; the binary
  findability rule is evaluated against the full returned list at the lane cap
  (`LANE_TOP_K`), so a relevant entry ranked between 11 and the cap passes the
  binary rule while the snapshot keeps its top-10 display. The snapshot is the
  frozen behavior record of the release: it serves the
  generation-time read-back verification and release-to-release diffing

### Generation (package time)

The KDB index generation rides the existing post-assembly step in
`step3-build-packages.sh` that regenerates `embeddings.db` through the packaged
launcher: the same invocation (or a sibling one against the same assembled package)
additionally writes `kdb-index.json` into the bundle directory, before the bundle is
copied into the package layouts. Concretely, `build-embedding-db` gains an optional
`--kdb-index-output` flag (reusing its boot, its fail-closed handling, and its
read-back verification; the rulings of 2026-11-27 already demand "no double build")
- whether it is a flag or a sibling command is the plan's call, the boot is the
  expensive part and is already paid.

The generation against the packaged launcher runs against the packaged corpus - the
exact bytes users receive - which is the strongest possible verification point:

1. loads the packaged corpus and `curated-queries.json` from the jipipe-core jar,
2. builds the lexical index and relation graph,
3. runs every curated query through the freshly built two-lane `KnowledgeService`,
4. checks the binary findability rule per query (the exact node-id and
   `error:<node-id>` forms must yield their declaring entry); on violation the step
   fails the package build with the query id, the entry key, and the result set.
   Best-effort observations are printed, never fatal,
5. writes `kdb-index.json` through staged verification: the artifact is written to a
   unique staging file in the destination's directory, the staging file is read back
   and verified, and only a fully verified staging file is moved into place. A failed
   verification removes the staging file and leaves any pre-existing destination
   byte-for-byte untouched,
6. reads the file back and verifies header, entry counts, and a deterministic sample
   of the snapshot against the in-memory state; any mismatch aborts with exit code 1
   and removes the written file.

The same command is runnable outside packaging (dev checkout, CI test stage) for
inspection: it prints every curated query's full result list, so a new spurious hit
is visible in the terminal or the CI log without any red test. In a dev checkout it
reads the corpus from the source tree and writes wherever `--output` points; it
never writes into the source tree on its own.

### Runtime loading

`KnowledgeService` resolves the artifact the same way it already resolves the KDB
vector files: through `EmbeddingModelBundle.resolveBundleDir()`, file
`kdb-index.json`.

- **Artifact present, hash matches**: the index, graph edges, and snapshot are
  reconstructed from the artifact and the service serves exactly the shipped state.
- **Artifact present, hash mismatch**: the service rebuilds index and graph in
  memory from the corpus and logs a warning that the bundle is inconsistent with the
  shipped corpus (a broken package; should be impossible, the check is defense in
  depth).
- **Artifact absent**: the normal path for development checkouts, tests, and minimal
  builds. The service builds index and graph in memory from the corpus - the pure
  Java path, milliseconds. No warning: in development this is simply how the service
  works, and it means a developer's new or edited entry is live at the next service
  construction with zero steps (the "on demand at startup" behavior).

The vector lane is unaffected: it keeps reading its hash-keyed files from the bundle
and the user cache as today, and it stays outside the artifact and the snapshot
contract (below).

### Golden contract

The failure rule is uniform across node search and KDB retrieval: **for an entity
with a name (a node, a corpus entry), a check fails only when the exact name does not
yield that entity within the result set** - a genuine search algorithm failure. The
result set is the search's full returned list at the lanes' own cap, not a UI page:
membership is the contract, rank is best effort. Everything else the solver does is
best effort and must never fail a build or a
package: a concept query not finding a related entry, a precision assertion not
holding, a relation neighbor not being reached, a ranking that places an item low.
Best-effort observations are recorded and printed, so semantic reach is measurable
and visible, but they cannot block a merge or a release.

1. **CI test stage (every MR)**: the registry gate (launcher) validates the
   declarations: every in-scope node has at least one declaration, every declaration
   references a registered node id, and every declaration carries a rationale. Then
   the binary findability check: the declared query, run through
   `JIPipeEnhancedNodeDatabaseSearch`, must return the declaring node within its
   result set - fail otherwise (a genuine search algorithm failure). Any further
   assertion a declaration carries (top-window placement, absence of other ids) is
   best effort: reported, never failing. A corpus-only jipipe-core test applies the
   same rule to the corpus-level queries: the exact node-id and `error:<node-id>`
   forms must yield the declaring entry (binary); concept, cross-domain, relation,
   and expected-empty assertions are best-effort observations. The two-lane service
   is constructed fresh from the packaged corpus, never the `KnowledgeService`
   singleton (which may carry a vector lane on a dev machine); the snapshot is the
   two-lane contract (lexical + relation, ruling 2026-11-20).
2. **Package stage (every release)**: the generation step runs the same checks
   against the packaged corpus bytes and prints the full per-query result lists.
   Best-effort observations are printed, never fatal; a binary failure aborts the
   package with the query id, the node or entry key, and the result set.

The exact-set assertion as a hand-maintained test expectation is retired. A spurious
new hit that pollutes an unrelated query's results (today's
`pytorch-image-classification` case) is not a retrieval failure under this rule: the
node is findable through its own declaration, and the polluted query only carries a
best-effort observation. The facts stay reviewable in the packaging log; nothing
blocks a merge over best-effort quality.

### Workflows

- **Developer adds a node**: annotate the class with its findable declaration (the
  registry gate fails until it has one). This is the completeness side of the
  contract and is owned by whoever writes the node.
- **Developer adds or edits a corpus entry**: edit the yaml (and provenance doc).
  Done. CI runs the declaration and findability gates on the MR; packaging generates
  the artifact from the merged state. Optionally run the command locally to inspect
  the full result lists before pushing.
- **Packaging**: the existing embedding-DB regeneration step gains the KDB index
  output. Nothing else changes; the bundle ships in every package format as today.
- **End users**: the artifact is always present in a full package and always matches
  its corpus by construction (generated from the same bytes); retrieval serves the
  frozen state.
- **Dev startup (IDE)**: no artifact exists, the service is always the live in-memory
  build; a new entry applies at the next service construction automatically. The
  earlier "detect change at startup and self-heal" question dissolves: development is
  always live, and the hash check only guards the shipped bundle.

## Guarantee chains

**End users always get a consistent artifact.** The artifact is generated from the
exact packaged corpus after assembly and verified (binary findability rule plus
read-back) before
the bundle is copied into the package layouts. Presence and freshness are by
construction, not by gate: there is no committed copy that could go stale, no
freshness gate to bypass, and no regeneration step a contributor could forget.

**Development is always live.** No artifact exists in a dev checkout, so the service
always rebuilds in memory from the current corpus at construction - new entries apply
at the next startup with zero steps. The runtime hash check exists only for the
shipped bundle (defense in depth against a broken package).

## Phase 2 (named, not designed here)

The node search repetition of the same pattern, to get its own design after phase 1
lands:

- the golden-set window expectations (`NodeSearchGoldenSetTest` `golden-set.json`)
  are reclassified under the uniform failure rule: the 94 cases' window and rank
  assertions become best-effort observations (the dump and worklist flow already
  exists; the worklist is the measured backlog, not a gate), and the binary layer -
  every registered node is found by its exact name - becomes the node search's
  executed contract. The registry-derived nature of the node database still needs a
  decision (the shipped JEMB governs the built-in set; user plugins extend live, so
  the scorer's live DF/IDF over user-plugin additions needs a defined merge rule);
- the description quality gate keeps gating: it is a per-node completeness contract
  (every in-scope node's description covers its name's content words), self-contained
  per node and stable under growth, exactly the class of check the uniform failure
  rule allows to fail. Its hand-maintained scope prefix list becomes a structural
  rule derived from how an entry's description text originates (JIPipe-authored vs
  third-party metadata), so new auto-import families stop requiring test edits;
- the findable-declaration annotation, the declaration completeness gate, and the
  exact-name findability gate land here (they are node-search contracts over the
  full registry); phase 1's KDB side consumes the same declarations as best-effort
  evaluation material;
- package-time verification rides the same post-assembly step (the JEMB is already
  regenerated there).

## Builder check decisions (2026-12-10, amended same day)

The builder check raised eight questions; the resolutions are integrated above. The
amendments (package-time generation; the uniform best-effort failure rule) supersede
the invariant-related details; the rest stand:

1. **Test module**: the corpus-level query tests run in jipipe-core, corpus-only, no
   registry boot, fresh two-lane service per test. `KdbCorpusIntegrityTest` stays in
   the launcher. The declaration and exact-name gates run in the launcher (full
   registry).
2. **Snapshot lanes**: two-lane only; the vector lane is outside the artifact and the
   snapshot contract, per the ruling of 2026-11-20; tests never use the service
   singleton.
3. **Serving from the artifact**: on hash match the runtime reconstructs the index
   from the stored per-document token streams via a package-private
   `KdbLexicalIndex` factory (`build()` stays the single scoring truth); graph edges
   come from the loaded entries, verified against the stored edge list.
4. **Module ownership**: artifact model, hash computation, curated-query model, and
   loader live in jipipe-core (`api/knowledge`); the launcher only hosts the command
   side and reuses `KnowledgeService.packagedCorpusRoot()`.
5. **No registry requirement for the KDB index itself**: the corpus queries are
   corpus-internal; the generation rides the packaged-launcher step because the boot
   is already paid there, not because it needs the registry. The `generator` header
   field records the scoring constants; the findability checks at both verification
   points are what enforce the contract.
6. **Corpus hash definition**: `*.yaml` below `entries/` plus `curated-queries.json`,
   sorted relative paths with `/` separators, fail-closed on empty. (Superseded
   detail: there is no committed artifact, so the hash guards the bundle file only.)
7. **Runtime failure modes**: missing artifact is the normal development path (live
   rebuild, no warning); a present-but-mismatched artifact warns and rebuilds. The
   fail-closed rule applies to generation and the package stage.
8. **Command output contract**: print every curated query's full result list; fail
   (exit 1, no write) only on a binary findability violation or a read-back
   mismatch; best-effort observations are printed and never fatal.

## What is left to the builder

- exact JSON field names and layout of `kdb-index.json` and the corpus-level
  `curated-queries.json` (deterministic serialization with exact double round-trip is
  the requirement), and the annotation's attribute names,
- how the registry gate enumerates "in-scope" nodes (the description gate's
  third-party scope rule is the nearest precedent; the is-findable check needs the
  same structural rule rather than an exemption list),
- whether a node's declared query additionally carries a KDB expectation when the
  node is not reflected in the corpus (decide fail, skip with a coverage warning, or
  per-node opt-out),
- `--kdb-index-output` on `build-embedding-db` versus a sibling command (the boot is
  shared either way; the rulings' "no double build" constrains the packaging step),
- the precise warning wording and log channel for the bundle-mismatch case,
- the packaging step's failure surfacing (which log lines name the failing curated
  query and its rationale).
