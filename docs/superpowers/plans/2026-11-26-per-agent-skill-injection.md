# Per-Agent Skill Injection Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Provision JIPipe's agent context using each launched agent's own conventions (instruction file + skill directory), with a generic fallback for unknown agents and the MCP skill operations as the always-available fallback route.

**Architecture:** A data-only mapping class (`AcpAgentConventions`) resolves a launch config (registry id, then command basename) to an instruction file, a skill root, and a discovery note. `AcpAgentContextProvisioner` takes the conventions and writes exactly those files. `AcpSessionManager.open()` passes the session's launch config. The skill bodies' discovery line becomes convention-provided text.

**Tech Stack:** Java 21, Maven, JUnit 5, Jackson 2.

**Spec:** `docs/superpowers/specs/2026-11-25-acp-agent-context-auth-export-design.md`, section "Per-agent injection (user requirement, 2026-11-26)".

## Global Constraints

- No em dashes (U+2014) or en dashes (U+2013) anywhere: code, Javadoc, comments, resource markdown.
- Agent ids and directory names are stable string literals in one constants class; never derived from class names.
- No Swing tests; headless tests only. `mvn -q compile -pl jipipe-core` before claiming any Java step done.
- Commits: `type(#1376): subject`, lowercase imperative, explicit git add.
- User content preservation stays as shipped (marker block upsert, LF normalization, stray-marker behavior) - this plan changes WHICH files are written, never HOW a file is spliced.
- The MCP fallback is never removed: `list_skills`/`load_skill` keep serving whatever is provisioned, regardless of agent.

## Review Focus

1. **A Claude session must not receive `.opencode/` files, and an opencode session must not receive `CLAUDE.md`** - the exact defect this plan fixes.
2. **Unknown agents must still get a working context** (AGENTS.md + `.agents/skills/`), never nothing and never a crash.
3. **The debug agent keeps working** for every existing test (it maps to the generic fallback).
4. **A null or unrecognized launch config** (record whose config was deleted) must not fail the session open.
5. **The MCP read-back still finds every provisioned skill** for every convention root (the catalog reads `.opencode/skills` today; it must read whatever root the session used, or all roots).

---

### Task 1: The conventions table

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentConventions.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentConventionsTest.java`

**Interfaces:**
- Consumes: `AcpLaunchConfig` (getters `getId()`, `getCommand()`), registry ids as literals.
- Produces: `record AcpAgentConventions(String instructionFile, String skillRoot, String discoveryNote)`; `static AcpAgentConventions AcpAgentConventions.forLaunchConfig(AcpLaunchConfig config)`; `static AcpAgentConventions GENERIC`; `static final List<String> ALL_SKILL_ROOTS` (`List.of(".opencode/skills", ".claude/skills", ".agents/skills")`, the order Task 4 relies on); constants `OPENCODE_ID`, `CLAUDE_ID`, `GEMINI_ID`, and the file/root literals (`AGENTS.md`, `CLAUDE.md`, `.opencode/skills`, `.claude/skills`, `.agents/skills`).

- [ ] **Step 1: Write the failing test**

```java
@Test
void opencodeGetsAgentsMdAndOpencodeSkills() {
    AcpAgentConventions c = AcpAgentConventions.forLaunchConfig(config("opencode", "/usr/bin/opencode"));
    assertEquals("AGENTS.md", c.instructionFile());
    assertEquals(".opencode/skills", c.skillRoot());
}

@Test
void claudeGetsClaudeMdAndClaudeSkills() {
    AcpAgentConventions c = AcpAgentConventions.forLaunchConfig(config("claude-acp", "/x/claude-agent-acp"));
    assertEquals("CLAUDE.md", c.instructionFile());
    assertEquals(".claude/skills", c.skillRoot());
}

@Test
void geminiGetsAgentsMdAndInteropSkills() {
    AcpAgentConventions c = AcpAgentConventions.forLaunchConfig(config("gemini", "/x/gemini"));
    assertEquals("AGENTS.md", c.instructionFile());
    assertEquals(".agents/skills", c.skillRoot());
}

@Test
void unknownAgentAndNullConfigFallBackToGeneric() {
    assertEquals(AcpAgentConventions.GENERIC, AcpAgentConventions.forLaunchConfig(config("some-agent", "/x/some-agent")));
    assertEquals(AcpAgentConventions.GENERIC, AcpAgentConventions.forLaunchConfig(null));
}

@Test
void commandBasenameResolvesWhenTheIdIsCustom() {
    // an agent the user installed by hand: no registry id, but a recognisable command
    assertEquals(".claude/skills", AcpAgentConventions.forLaunchConfig(config("my-claude", "/opt/claude-agent-acp")).skillRoot());
}

@Test
void everyConventionNamesItsDiscoveryRoute() {
    for (AcpAgentConventions c : List.of(AcpAgentConventions.OPENCODE, AcpAgentConventions.CLAUDE,
            AcpAgentConventions.GEMINI, AcpAgentConventions.GENERIC)) {
        assertFalse(c.discoveryNote().isBlank());
        assertTrue(c.discoveryNote().contains("list_skills"), "the MCP fallback is always named: " + c);
    }
}
```

- [ ] **Step 2: Run it, confirm failure** (`AcpAgentConventions` missing).

- [ ] **Step 3: Implement** the constants (`OPENCODE`, `CLAUDE`, `GEMINI`, `GENERIC` instances of the record, four literals, `ALL_SKILL_ROOTS`), four convention instances, and `forLaunchConfig`: match registry id first (`opencode`, `claude-acp`, `gemini`, plus the registry's `claude-agent-acp` repository naming if present), then the launch command's basename (`opencode`, `claude-agent-acp`/`claude`, `gemini`), else `GENERIC`. Cross-product: `forLaunchConfig` must never throw on a null or blank command.

- [ ] **Step 4: Run green.**

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentConventions.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentConventionsTest.java
git commit -m "feat(#1376): per-agent conventions table"
```

---

### Task 2: Provisioner writes the convention's files

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentContextProvisioner.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentContextProvisionerTest.java` (extend; keep every existing test and adapt only the ones that asserted the union)

**Interfaces:**
- Consumes: `AcpAgentConventions` (Task 1).
- Produces: `static void provision(Path contextDir, AcpAgentConventions conventions)`; the existing single-arg `provision(Path)` keeps working and delegates with `AcpAgentConventions.GENERIC`.

- [ ] **Step 1: Write the failing tests**

1. `opencodeWritesOnlyItsOwnFiles` - provision with `OPENCODE`: `AGENTS.md` and `.opencode/skills/<id>/SKILL.md` exist; `CLAUDE.md` and `.claude/skills` do NOT.
2. `claudeWritesOnlyItsOwnFiles` - mirror of the above with `CLAUDE`.
3. `geminiWritesInteropSkills` - `AGENTS.md` + `.agents/skills/<id>/SKILL.md`, no `.opencode`.
4. `genericFallbackWritesInteropSkills` - `GENERIC` writes `AGENTS.md` + `.agents/skills`, no `CLAUDE.md`.
5. `existingUpsertContractsStillHold` - the shipped marker tests (file absent, unmarked append, marked replace, CRLF normalization, byte-stable, no-throw) run for the `OPENCODE` convention.

- [ ] **Step 2: Run, confirm the new per-agent tests fail and the upsert contracts pass.**

- [ ] **Step 3: Implement** - `provision(dir, conventions)` writes `conventions.instructionFile()` via the existing `upsertBlock` and every skill to `<dir>/<conventions.skillRoot()>/<id>/SKILL.md`. Delete the hard-coded `CLAUDE.md` second write and the hard-coded `.opencode`/`.claude` double write. The single-arg overload delegates with `GENERIC`.

- [ ] **Step 4: Run the class green** (all existing + five new).

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentContextProvisioner.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentContextProvisionerTest.java
git commit -m "feat(#1376): provision only the launched agent's files"
```

---

### Task 3: Wire the launch config through the session open

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionManager.java` (the `provision(cwd)` call at ~line 262 already has `config` resolved just above at ~241; pass the conventions)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentContextProvisioner.java` (only if the call-site signature needs the aim - no other change)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpSessionManagerInMemoryTest.java` (extend)

**Interfaces:**
- Consumes: `AcpAgentConventions.forLaunchConfig(AcpLaunchConfig)` (Task 1), `provision(Path, AcpAgentConventions)` (Task 2).
- Produces: no new public API; the observable behavior is the on-disk convention per session.

- [ ] **Step 1: Write the failing test** - open a session against a temp cwd with a launch config whose id is `opencode`; assert `AGENTS.md` and `.opencode/skills/jipipe-pipelines/SKILL.md` exist and `CLAUDE.md` does not. Second case: a config with an unknown id; assert `AGENTS.md` and `.agents/skills/jipipe-pipelines/SKILL.md`.

- [ ] **Step 2: Run, confirm failure** (the current provisioner writes both).

- [ ] **Step 3: Implement** - resolve `AcpAgentConventions.forLaunchConfig(config)` once in `open()` and pass it to `provision`; a null config (deleted) falls back to `GENERIC` inside `forLaunchConfig` so the call site stays simple. Keep the existing try/catch so provisioning can never block the open.

- [ ] **Step 4: Run the class green** plus `AcpDebugAgentSdkChainTest` (regression: the debug agent maps to GENERIC).

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionManager.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpSessionManagerInMemoryTest.java
git commit -m "feat(#1376): sessions provision their own agent's conventions"
```

---

### Task 4: The skill catalog reads every convention root

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentSkillCatalog.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/SkillOperations.java` (if it passes a root)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentSkillCatalogTest.java` (extend)

**Interfaces:**
- Consumes: `AcpAgentConventions` roots (Task 1).
- Produces: `AcpAgentSkillCatalog.list(contextDir)` searches `.opencode/skills`, `.claude/skills`, `.agents/skills` in that order and returns the union with duplicates by id resolved to the first root (open code precedence is irrelevant for JIPipe's own ship set, which has identical bodies; first-root-wins is the documented, deterministic rule).

- [ ] **Step 1: Write the failing test** - write one skill under `.claude/skills` only and one under `.agents/skills` only; assert `list()` returns both, and `body(contextDir, id)` returns each body.

- [ ] **Step 2: Run, confirm failure** (today only `.opencode/skills` is read).

- [ ] **Step 3: Implement** - iterate `AcpAgentConventions.ALL_SKILL_ROOTS` (a new constant list in Task 1's class: `.opencode/skills`, `.claude/skills`, `.agents/skills`); per id keep the first match; keep the containment check and `InvalidPathException` handling per root.

- [ ] **Step 4: Run the class green** plus `SkillOperationsTest` and `ProvisionedSkillsServedOverMcpTest`.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentSkillCatalog.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentSkillCatalogTest.java
git commit -m "feat(#1376): the skill read-back serves every convention root"
```

---

### Task 5: Convention-aware discovery note in the skills, ship-set matrix pin, wave record

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentContextProvisioner.java` (append the convention's discovery note to each written skill body, below the frontmatter, as a final "Discovery" line)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentContextShipSetTest.java` (extend)
- Modify: `docs/superpowers/specs/2026-11-25-acp-agent-context-auth-export-design.md` (sub-wave record)

**Interfaces:**
- Consumes: the four conventions' `discoveryNote` (Task 1).
- Produces: no new API.

- [ ] **Step 1: Write the failing tests**

1. `provisionedSkillNamesItsDiscoveryRoute` - provision with `CLAUDE` into a temp dir; the written SKILL.md contains a line naming `.claude/skills` and the MCP fallback `list_skills`; provision with `OPENCODE`; the line names `.opencode/skills`.
2. `perAgentMatrixWritesExactlyItsOwnFiles` - the Review Focus 1 pin: for each of the four conventions, the set of provisioned files equals exactly `{instruction file, <root>/<id>/SKILL.md x 7}`.

- [ ] **Step 2: Run, confirm failure.**

- [ ] **Step 3: Implement** the discovery-line append (a single line appended to the body at write time; the classpath resource stays convention-neutral) and the tests.

- [ ] **Step 4: Run the ship-set and provisioner classes green**, then the full `jipipe-core` suite once (this is the sub-wave's last code change).

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentContextProvisioner.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentContextShipSetTest.java \
        docs/superpowers/specs/2026-11-25-acp-agent-context-auth-export-design.md
git commit -m "feat(#1376): skills state their per-agent discovery route"
```

---

## Verification (after all tasks)

- Full `mvn -q clean test -pl jipipe-core` (expected: previous 2047+ new tests, 0 failures, the 2 known env-conditional skips) and `mvn test -pl jipipe-launcher -am` (173, 0 failures); revert the launcher's regenerated side-effect files before committing anything.
- Eye check: start an opencode session in a project (only `AGENTS.md` + `.opencode/skills/` appear), then a Claude session in the same project (`CLAUDE.md` + `.claude/skills/` added, the opencode files untouched and not rewritten), then confirm `list_skills` still returns the seven skills in both.