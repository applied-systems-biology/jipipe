# System Template Embedding IDs Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make plugin-provided (System) node templates serve their AI-search embeddings from the prebuilt bundle instead of re-embedding ~421 templates on the first search of every session (#1469).

**Architecture:** Two code changes: (1) a deterministic, content-derived UUID assigned to every plugin template at the `addFromPlugin` chokepoint, so the search entry id `node-template:<uuid>` is stable across launches and equals the build-time key; (2) `JIPipeAINodeDatabaseSearch.isGlobalEntry` routes System-scope template entries into the global (persistent, prebuilt) embedding tier instead of the transient local one. The shipped `embeddings.db` realigns automatically on the next distribution build (the `build-embedding-db` step embeds all entries under `entryToId`).

**Tech Stack:** Java 21, JUnit 5 + AssertJ (jipipe-core test tree), Maven.

**Spec:** `docs/superpowers/specs/2026-12-13-system-template-embedding-ids-design.md`

## Global Constraints

- Java 21; Maven module `jipipe-core`; tests run offline:
  `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn test -pl jipipe-core -o`
- No em dashes or en dashes in code, Javadoc, comments, or strings - plain hyphens only.
- No git worktrees; work on a plain branch in the primary checkout
  (`/fastdata/src/jipipe-3`). Branch: `1469-stable-system-template-embedding-ids`, cut from `master`.
- Branch naming / MR contract: milestone must be OPEN ("AI features roundup 2026-12"),
  exactly one `semver::*` label (`semver::nobump`), never push with `-o ci.skip`.
- Test verification: check the surefire summary / exit code, never grepped `-q` silence.
- The 420 sidecar patterns are registered in the test profile by
  `TaxonomyPlugin.registerSystemTemplates()` via the deferred
  `scheduleRegisterTemplate` -> `registerTemplate` -> `addFromPlugin` funnel;
  `JIPipe.ensureInstance()` completes that registration.

## Review Focus

- A template whose content changes between versions gets a new id and is
  re-embedded once (self-healing) - a reviewer should expect exactly the
  changed templates to re-embed, never all 420. Pinned by: the derivation
  hashes name + description + data (Task 1 test).
- Two plugin templates with identical name + description + data would derive
  the same UUID and collide in the database. Expectation: the shipped set has
  no collisions, and a real collision is a template-authoring bug. Pinned by:
  the uniqueness assertion (Task 2).
- Any future code path that registers a plugin template WITHOUT
  `addFromPlugin` would keep a random UUID while being System-scoped, putting
  an unstable key into the persistent global tier (per-launch orphan keys).
  Expectation: `addFromPlugin` stays the single funnel. Not test-pinnable;
  reviewers must guard it (noted in `addFromPlugin`'s Javadoc).
- Old user caches contain orphaned `node-template:<old-random>` keys after the
  upgrade. Expectation: harmless - they are never looked up again. No test;
  noted for the release note.

---

### Task 1: `JIPipeNodeTemplate.deterministicPluginTemplateUUID`

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/JIPipeNodeTemplate.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/JIPipeNodeTemplateDeterministicIdTest.java` (create; `@BeforeAll` boots `JIPipe.ensureInstance()` so `JIPipeNodeTemplate` dependencies resolve)

**Interfaces:**
- Produces: `public static UUID deterministicPluginTemplateUUID(JIPipeNodeTemplate template)` - pure function, no service access. Later tasks call it and rely on: equal content -> equal UUID; changed `name`/description/`data` -> different UUID.

- [ ] **Step 1: Write the failing test**

```java
@Test
void derivationIsPureAndContentSensitive() {
    JIPipeNodeTemplate a = template("Name A", "Desc", "{\"nodes\": []}");
    JIPipeNodeTemplate a2 = template("Name A", "Desc", "{\"nodes\": []}");
    JIPipeNodeTemplate b = template("Name A", "Desc", "{\"nodes\": [1]}");
    assertThat(JIPipeNodeTemplate.deterministicPluginTemplateUUID(a))
            .isEqualTo(JIPipeNodeTemplate.deterministicPluginTemplateUUID(a2))
            .isNotEqualTo(JIPipeNodeTemplate.deterministicPluginTemplateUUID(b))
            .isNotNull();
}

private static JIPipeNodeTemplate template(String name, String description, String data) {
    JIPipeNodeTemplate t = new JIPipeNodeTemplate();
    t.setName(name);
    t.setDescription(new HTMLText(description));
    t.setData(data);
    return t;
}
```

(`template.setData(String)` exists - the sidecar loader calls it; `HTMLText` is `org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText`.)

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn test -pl jipipe-core -Dtest=JIPipeNodeTemplateDeterministicIdTest -o`
Expected: compile ERROR - `cannot find symbol: method deterministicPluginTemplateUUID`.

- [ ] **Step 3: Implement the helper in `JIPipeNodeTemplate`**

Public static method with Javadoc stating the stability contract (#1469): canonical UUID from the first 16 bytes of SHA-256 over UTF-8 `name + '\u0000' + Objects.toString(description.getHtml(), "") + '\u0000' + Objects.toString(data, "")` (`ByteBuffer.wrap(hash, 0, 16)` -> `new UUID(high, low)`); `NoSuchAlgorithmException` rethrown as `IllegalStateException`.

- [ ] **Step 4: Run test to verify it passes**

Run: same as Step 2. Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/JIPipeNodeTemplate.java jipipe-core/src/test/java/org/hkijena/jipipe/api/JIPipeNodeTemplateDeterministicIdTest.java
git commit -m "feat(#1469): content-derived deterministic UUID for plugin templates"
```

### Task 2: Assign the derived UUID in the `addFromPlugin` funnel

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/service/components/JIPipeNodeTemplatesServiceComponent.java:105` (`addFromPlugin`)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/JIPipeNodeTemplateDeterministicIdTest.java` (extend)

**Interfaces:**
- Consumes: `JIPipeNodeTemplate.deterministicPluginTemplateUUID` (Task 1), `JIPipe.getNodeTemplates().getAllTemplates(null)`, `JIPipeNodeTemplate.SOURCE_EXTENSION`.
- Produces: the invariant every later task and the runtime rely on - every plugin template in a booted registry carries exactly `deterministicPluginTemplateUUID(t)` as its UUID.

- [ ] **Step 1: Write the failing test**

```java
@Test
void pluginTemplatesCarryTheDerivedUuidAndAreUnique() {
    List<JIPipeNodeTemplate> templates = JIPipe.getNodeTemplates().getAllTemplates(null).stream()
            .filter(t -> JIPipeNodeTemplate.SOURCE_EXTENSION.equals(t.getSource()))
            .toList();
    assertThat(templates).as("test profile ships the sidecar patterns").hasSizeGreaterThan(400);
    Set<UUID> ids = new HashSet<>();
    for (JIPipeNodeTemplate t : templates) {
        assertThat(t.getUUID()).isEqualTo(JIPipeNodeTemplate.deterministicPluginTemplateUUID(t));
        ids.add(t.getUUID());
    }
    assertThat(ids).as("no content collisions in the shipped set").hasSize(templates.size());
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn test -pl jipipe-core -Dtest=JIPipeNodeTemplateDeterministicIdTest -o`
Expected: FAIL - the booted templates still carry random per-load UUIDs (`isEqualTo` mismatch).

- [ ] **Step 3: Implement in `addFromPlugin`**

First statement of `addFromPlugin`: `nodeTemplate.setUUID(JIPipeNodeTemplate.deterministicPluginTemplateUUID(nodeTemplate));` with a short Javadoc note on the method: plugin templates must always funnel through here so their ids stay deterministic (#1469) - a registration path that bypasses this method puts an unstable key into the persistent global embedding tier.

- [ ] **Step 4: Run test to verify it passes**

Run: same as Step 2. Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/service/components/JIPipeNodeTemplatesServiceComponent.java jipipe-core/src/test/java/org/hkijena/jipipe/api/JIPipeNodeTemplateDeterministicIdTest.java
git commit -m "fix(#1469): assign deterministic UUIDs to plugin templates at registration"
```

### Task 3: System-scope templates are global-tier entries

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/nodes/database/JIPipeAINodeDatabaseSearch.java` (`isGlobalEntry`, around line 143)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/nodes/database/AINodeDatabaseSearchTieringTest.java` (create; `@BeforeAll` boots `JIPipe.ensureInstance()`)

**Interfaces:**
- Consumes: `CreateNewNodesByTemplateDatabaseEntry(JIPipeNodeTemplate, TemplateScope)`, `getScope()`, `TemplateScope.System/Global/Downloaded/Project`, `CreateNewNodeByInfoDatabaseEntry(String, JIPipeNodeInfo)` with any info from `JIPipe.getNodes().getRegisteredNodeInfos()`.
- Produces: `isGlobalEntry` true for System-scope template entries - the contract `SearchRun.run()` uses to pick the global (prebuilt) tier.

- [ ] **Step 1: Write the failing test**

```java
@Test
void systemScopeTemplatesAreGlobalOtherScopesAreLocal() {
    for (TemplateScope scope : TemplateScope.values()) {
        JIPipeNodeTemplate t = new JIPipeNodeTemplate();
        t.setName("Tiering " + scope);
        CreateNewNodesByTemplateDatabaseEntry entry = new CreateNewNodesByTemplateDatabaseEntry(t, scope);
        assertThat(JIPipeAINodeDatabaseSearch.isGlobalEntry(entry))
                .as("scope %s", scope)
                .isEqualTo(scope == TemplateScope.System);
    }
}

@Test
void nodeInfoEntriesRemainGlobal() {
    JIPipeNodeInfo info = JIPipe.getNodes().getRegisteredNodeInfos().values().iterator().next();
    assertThat(JIPipeAINodeDatabaseSearch.isGlobalEntry(new CreateNewNodeByInfoDatabaseEntry("create-node-by-info:" + info.getId(), info))).isTrue();
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn test -pl jipipe-core -Dtest=AINodeDatabaseSearchTieringTest -o`
Expected: FAIL on the System scope case (`false` instead of `true`).

- [ ] **Step 3: Implement in `isGlobalEntry`**

After the existing id-prefix `return true` block, return `true` for `entry instanceof CreateNewNodesByTemplateDatabaseEntry t && t.getScope() == TemplateScope.System`, with the #1469 rationale comment (prebuilt under deterministic ids; transient local tier would re-embed every start). Keep the trailing `return false`.

- [ ] **Step 4: Run test to verify it passes**

Run: same as Step 2. Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/nodes/database/JIPipeAINodeDatabaseSearch.java jipipe-core/src/test/java/org/hkijena/jipipe/api/nodes/database/AINodeDatabaseSearchTieringTest.java
git commit -m "fix(#1469): serve System templates from the global (prebuilt) embedding tier"
```

### Task 4: Builder-vs-runtime alignment contract

**Files:**
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/nodes/database/AINodeDatabaseSearchTieringTest.java` (extend with a second test method)

**Interfaces:**
- Consumes: `JIPipeNodeDatabase.getInstance()`, `new JIPipeNodeDatabaseBuilderRun(database).run()`, `JIPipeEmbeddingDatabase.entryToId(entry)`, Task 2's invariant.

- [ ] **Step 1: Write the failing-or-passing contract test** (this is a regression guard; it passes once Tasks 1-3 are in and pins the alignment)

```java
@Test
void nodeDatabaseTemplateEntryIdsMatchTheDerivedUuids() {
    JIPipeNodeDatabase database = JIPipeNodeDatabase.getInstance();
    new JIPipeNodeDatabaseBuilderRun(database).run();
    Set<String> entryIds = database.getEntries().stream()
            .map(JIPipeEmbeddingDatabase::entryToId)
            .filter(id -> id.startsWith("node-template:"))
            .collect(Collectors.toSet());
    Set<String> expected = JIPipe.getNodeTemplates().getAllTemplates(null).stream()
            .filter(t -> JIPipeNodeTemplate.SOURCE_EXTENSION.equals(t.getSource()))
            .map(t -> "node-template:" + JIPipeNodeTemplate.deterministicPluginTemplateUUID(t))
            .collect(Collectors.toSet());
    assertThat(entryIds).isEqualTo(expected);
}
```

- [ ] **Step 2: Run the test**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn test -pl jipipe-core -Dtest=AINodeDatabaseSearchTieringTest -o`
Expected: PASS (with Tasks 1-3 in place). A mismatch here means the builder and the search disagree on ids - the exact defect class that caused #1469.

- [ ] **Step 3: Commit**

```bash
git add jipipe-core/src/test/java/org/hkijena/jipipe/api/nodes/database/AINodeDatabaseSearchTieringTest.java
git commit -m "test(#1469): pin builder-vs-runtime alignment of template embedding ids"
```

### Task 5: Full verification, push, MR

**Files:** none new.

- [ ] **Step 1: Full jipipe-core test tree**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn test -pl jipipe-core -o`
Expected: BUILD SUCCESS, 0 failures / 0 errors in the surefire summary (exit code 0).

- [ ] **Step 2: Branch, commit, push**

Branch `1469-stable-system-template-embedding-ids` cut from `master` (design doc committed on it first:
`docs/superpowers/specs/2026-12-13-system-template-embedding-ids-design.md` +
`docs/superpowers/plans/2026-12-13-system-template-embedding-ids.md`).
Push WITHOUT `-o ci.skip`.

- [ ] **Step 3: Open the MR**

Title: `fix(#1469): deterministic system template UUIDs + global embedding tier`.
Description: root cause (random per-load UUIDs invalidate the prebuilt template vectors; evidence from the 7.1.3171 log + parsed bundle), the two changes, test evidence, upgrade note (one-time ~24 s re-embed into the user cache on the first session after upgrading; fresh installs never embed), `Fixes #1469`.
Labels: `Bug`, `Performance`, `semver::nobump`. Milestone: `AI features roundup 2026-12`. Move work item #1469 to that (open) milestone - it currently sits in the closed `Stable rollup 2026-12`, which fails the mr_gate.

- [ ] **Step 4: Monitor**

Set up the same 5-minute pipeline watcher pattern used for !328 (report green; the user merges; diagnose on failure).
