# System template embedding IDs: deterministic UUIDs + global tier (work item #1469)

Date: 2026-12-13
Status: approved
Related: #1469 (open), #1466 (fix in !328), #1409 (merged ranking), #1410 (distribution embedding DB regeneration)

## Intent and why

Every fresh start of a prebuilt JIPipe package re-embeds all ~421 system templates
through the ONNX embedding model on the first AI-contributed node search (~24 s of
CPU, the "LLM" AI-monitor indicator, 421 `Embedding:` log lines). The issue
suspected "the prebuilt embedding DB is invalidated". Verified root cause: it is
invalidated on every launch, by non-deterministic template IDs.

Evidence (installed stable 7.1.3171, log `631460bc...ndjson`, bundle parsed binary):

- The shipped `embedding-model-bundle/embeddings.db` contains **420 `node-template:*`
  vectors** (the build-time `build-embedding-db` run embedded all template entries).
- System templates ship as JSON resources **without** a `uuid` field;
  `JIPipeNodeTemplate` defaults to `UUID.randomUUID()`. Every launch mints fresh
  UUIDs, so the runtime entry ids (`node-template:<uuid>`) never match the
  build-time keys in the bundle. The 420 prebuilt vectors are unreachable.
- `JIPipeAINodeDatabaseSearch.isGlobalEntry` classifies only
  `create-node-by-info/-by-example/-by-custom` as global; everything else
  (templates) goes to the **local** tier, which is transient in-memory
  ("not persisted to disk"). So templates are never served from the bundle
  even if keys matched: they are re-embedded in the first `SearchRun` of every
  process, which the merged ranking's blocking wait turns into first-query latency.
- Node/example entries are unaffected: their ids are stable registration IDs, which
  is why the bundle's 2217 node keys match at runtime ("Global entries: 2217").
- The template UUID is used only for the transient search entry id and the MCP
  `template-id` lookup. No saved project or node data references it, so changing
  its derivation is safe (verified: `getUUID()` consumers = entry id + MCP lookup).

## Goals

- A prebuilt package serves system templates from the shipped bundle: zero
  template embedding work on first search, ever.
- Deterministic, reproducible template entry ids across launches and across
  build-time vs. runtime.
- No regression for user-authored templates (Global/Project/Downloaded scopes):
  they keep their persisted UUIDs and stay in the local transient tier.

## Non-goals

- No change to the JEMB format, the embedding model bundle layout, or
  `build-embedding-db` itself.
- No change to the merged ranking's blocking behavior (the spike is removed by
  removing the work, not by changing the wait; a brand-new user template may
  still pay a small one-time embed, which is legitimate).
- No migration of stale `node-template:*` keys in existing user caches (they are
  orphaned but harmless; the cache is a same-model id-keyed map).

## Constraints

- Template UUIDs must be stable across processes and identical between the
  distribution build (`build-embedding-db` boots the same registry) and runtime.
- The sidecar pattern id (the key in the committed `system-templates.json`,
  e.g. `chain-3-cellpose-inference-2-x-ij1-roi-filter-statistics-ij1-roi-to-rgb`)
  is a stable, versioned string - the natural deterministic input.
- Registered-ID rule: no code-derived registration IDs (node types, data types,
  ...). The template UUID is not a registration ID (not persisted in projects);
  deriving it from the committed sidecar id keeps it as stable as that id.
- Distribution build regenerates `embeddings.db` on every package build
  (`dist/build-distribution.sh` Linux leg, packaged launcher, full registry), so
  the bundle realigns automatically on the next build. No manual DB artifact
  ships in the MR.

## Approaches considered

1. **Deterministic UUID derived from the sidecar pattern id (chosen).**
   `TaxonomyPlugin.registerSystemTemplates()` sets
   `template.setUUID(sha256-uuid("jipipe-system-template:" + patternId))`.
   Pure, no data migration, no generator change (the sidecar generator is
   retired), identical in build and runtime by construction. A rename of a
   sidecar id changes that template's id and costs one re-embed - self-healing.
2. Persist a `uuid` field in `system-templates.json` / the 420 pattern files.
   Rejected: requires editing the retired generator and 420 committed files for
   the same guarantee; the sidecar id is already the stable identity.
3. Non-blocking search (return classic ranking, fold AI later). Rejected as the
   primary fix: hides the symptom, keeps the per-start re-embed cost and the
   monitor noise. The issue's expected behavior is "no embedding work", not
   "embedding work in the background".

## Design

1. **Deterministic plugin-template UUID (content-derived), assigned at the
   registration chokepoint.** New static helper
   `JIPipeNodeTemplate.deterministicPluginTemplateUUID(JIPipeNodeTemplate)`:
   canonical UUID from the first 16 bytes of SHA-256 over
   `name + '\u0000' + description.getHtml() + '\u0000' + data`.
   `JIPipeNodesServiceComponent.addFromPlugin` sets it on every plugin-provided
   template before registering. Rationale for the chokepoint and the inputs:
   - `addFromPlugin` is the single funnel every plugin-provided template passes
     through (`TaxonomyPlugin.registerSystemTemplates` schedules its 420 sidecar
     patterns into it; `JIPipeDefaultJavaPlugin.registerNodeTemplatesFromResources`
     is a second, generic source - a sidecar-id derivation in TaxonomyPlugin
     would not cover templates from other plugins).
   - The template content (name, description, graph data) is what the embedding
     text renders; the id therefore changes exactly when the content changes,
     which self-invalidates the cached vector (and
     `JIPipeEmbeddingDatabase.getVerifiedEmbedding`'s text-hash check backstops
     any field the id hash does not cover, e.g. a taxonomy-function change).
   - This mirrors the codebase's existing content-hash cache pattern (the KDB
     vector lane keys its cache by the rendered entry text's content hash).
2. **Tier reclassification** in `JIPipeAINodeDatabaseSearch.isGlobalEntry`:
   after the existing id-prefix checks, return `true` for
   `CreateNewNodesByTemplateDatabaseEntry` with `getScope() == TemplateScope.System`.
   All other scopes (Global/Downloaded/Project) stay local - user-specific or
   project-specific content, not in the bundle.
3. **Consequence (no code):** the next distribution build re-embeds the bundle
   under the stable keys via the existing `build-embedding-db` step. On upgrade
   from the current package, the first session live-embeds the 420 templates once
   into the persistent user cache (~24 s, one time); a *fresh* install of the new
   package never embeds them.

## Tests (headless, permanent)

- `JIPipeNodeTemplateDeterministicIdTest` (booted registry, test profile
  registers the 420 sidecar patterns):
  - the derivation is a pure function: equal content, equal UUID; different
    data, different UUID; never null;
  - every plugin template in the booted registry carries exactly the derived
    UUID (`addFromPlugin` assignment contract), and the derived ids are unique
    (no content collisions among the shipped set);
- `AINodeDatabaseSearchTieringTest`:
  `isGlobalEntry` is true for a System-scope template entry, false for
  Global/Downloaded/Project scopes and unchanged for the node/example prefixes;
- builder alignment (in the same or the id test class): after a
  `JIPipeNodeDatabaseBuilderRun`, the set of `node-template:*` entry ids equals
  `{ "node-template:" + derived(t) | t plugin template }` - the
  build-vs-runtime alignment contract that makes the regenerated bundle match.

## What is left to the builder

- Exact test file placement/naming per existing conventions.
- The `sha256`-to-UUID formatting detail (canonical hex/hyphen form) - keep it in
  one helper with a Javadoc stating the derivation and its stability contract.
- Whether the two-boot determinism check fits one JVM (re-read the sidecar and
  re-derive) or needs two registrations; both acceptable, must not depend on
  `System.nanoTime`/random.

## Verification and delivery (user-decided)

- Headless tests green locally (full `jipipe-core` tree).
- User verifies on a fresh **volvox** (development channel) install: first search
  shows no `Embedding: ... Sequence:` burst; `AI search index built` logs
  `Local entries` ~1 (user-template count), not ~421.
- After confirmation, release promotion carries both fixes (#1466 via !328,
  #1469 via this MR).
