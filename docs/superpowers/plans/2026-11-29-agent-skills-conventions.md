# Agent skills conventions: registry rows and frontmatter guard Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every known agent's session provisions the skill files its agent actually reads, and the shipped skills stay SKILL.md-standard conformant.

**Architecture:** Extend the existing `AcpAgentConventions` resolution table with rows for the real ACP registry ids (Codex, Cursor, GitHub Copilot, Goose, Amp map to the existing generic interop convention; Kiro and Windsurf get their own roots; `opencode-v2` maps to OpenCode), resolved by registry id and command basename exactly like the current rows. A new test in the skill catalog suite pins the shipped SKILL.md frontmatter to the standard. No write-path changes: skills stay plain duplicated files, one root per agent.

**Tech Stack:** Java 21, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-11-29-agent-skills-conventions-design.md`

## Global Constraints

- No em dashes or en dashes anywhere (code, Javadoc, comments, copy).
- All ids and directories are stable string literals, never derived from code names.
- No symlinks or links of any kind; no write-path changes (plain duplicated files, one root per agent).
- A session provisions exactly its own agent's root; unknown agents keep falling back to GENERIC (the unknown-agent test keeps pinning this).
- Launcher tests need `-am`; clean stale surefire reports before aggregating.

## Review Focus

- An agent id the registry adds later (not in the table) must still resolve to GENERIC, never throw: pinned by the existing `unknownAgentAndNullConfigFallBackToGeneric` plus the new rows' id-driven tests.
- A hand-installed agent whose launch command basename matches (e.g. `/opt/kiro-cli`) must resolve like its registry row: pinned per row in Task 1.
- The shipped skill descriptions stay under the 1024-character budget and carry no agent-only frontmatter fields: pinned in Task 2.
- `opencode-v2` (legacy registry id) must land on the OpenCode root, not GENERIC: pinned in Task 1.

---

### Task 1: Convention registry rows for Codex, Cursor, Copilot, Goose, Amp, Kiro, Windsurf

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentConventions.java` (constants block around lines 46-70, both `switch` blocks of `forLaunchConfig` around lines 106-140)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentConventionsTest.java` (extend)

**Interfaces:**
- Consumes: the existing `forLaunchConfig(AcpLaunchConfig)` resolution order (registry id, bare or `acp:agent:`-prefixed, then command basename, else GENERIC) and the existing test helper `config(id, command)`.
- Produces: two new public constants `KIRO` and `WINDSURF` (same record type `AcpAgentConventions(String instructionFile, String skillRoot, String discoveryNote)` as the existing `OPENCODE`/`CLAUDE`/`GEMINI`/`GENERIC`), and the extended resolution table. Nothing else consumes these names today; the provisioner consumes `forLaunchConfig` unchanged.

- [ ] **Step 1: Write the failing tests** in `AcpAgentConventionsTest`, in the file's existing style (one test per row, `config(id, command)` helper):

```java
@Test
void codexCursorCopilotGooseAndAmpGetTheInteropConvention() {
    for (String id : new String[]{"codex-acp", "cursor", "github-copilot-cli", "goose", "amp-acp"}) {
        AcpAgentConventions c = AcpAgentConventions.forLaunchConfig(config(id, "/usr/bin/" + id));
        assertEquals(AcpAgentConventions.GENERIC, c, id);
    }
}

@Test
void interopAgentsResolveByBasenameWhenTheIdIsCustom() {
    for (String base : new String[]{"codex", "cursor", "goose", "copilot", "amp"}) {
        AcpAgentConventions c = AcpAgentConventions.forLaunchConfig(config("my-agent", "/opt/" + base));
        assertEquals(AcpAgentConventions.GENERIC, c, base);
    }
}

@Test
void kiroGetsItsOwnSkillRoot() {
    assertEquals("AGENTS.md", AcpAgentConventions.forLaunchConfig(config("kiro", "/usr/bin/kiro")).instructionFile());
    assertEquals(".kiro/skills", AcpAgentConventions.forLaunchConfig(config("kiro", "/usr/bin/kiro")).skillRoot());
    assertEquals(".kiro/skills", AcpAgentConventions.forLaunchConfig(config("my-kiro", "/opt/kiro-cli")).skillRoot());
}

@Test
void windsurfGetsItsOwnSkillRoot() {
    assertEquals(".windsurf/skills", AcpAgentConventions.forLaunchConfig(config("my-windsurf", "/opt/windsurf")).skillRoot());
}

@Test
void legacyOpencodeRegistryIdResolvesToTheOpencodeConvention() {
    assertEquals(".opencode/skills", AcpAgentConventions.forLaunchConfig(config("opencode-v2", "/usr/bin/opencode")).skillRoot());
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn -pl jipipe-core test -Dtest=AcpAgentConventionsTest -Dsurefire.failIfNoSpecifiedTests=false -o`
Expected: FAIL (the new ids fall through to GENERIC; `opencode-v2` lands on GENERIC; the Kiro/Windsurf assertions fail on `.agents/skills`)

- [ ] **Step 3: Implement the rows in `AcpAgentConventions`**

Constants (same style as the existing ones, discovery note naming the root and the MCP `list_skills` fallback): `KIRO_ID = "kiro"`, `WINDSURF` convention (`AGENTS_MD` + `.windsurf/skills`), `KIRO` convention (`AGENTS_MD` + `.kiro/skills`). In both `switch` blocks of `forLaunchConfig`: registry ids `codex-acp`, `cursor`, `github-copilot-cli`, `goose`, `amp-acp` → `GENERIC`; `kiro` → `KIRO`; `opencode-v2` → `OPENCODE`; basenames `codex`, `cursor`, `goose`, `copilot`, `amp` → `GENERIC`, `kiro`, `kiro-cli` → `KIRO`, `windsurf` → `WINDSURF`.

- [ ] **Step 4: Run test to verify it passes**

Run: `mvn -pl jipipe-core test -Dtest=AcpAgentConventionsTest -Dsurefire.failIfNoSpecifiedTests=false -o`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentConventions.java jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentConventionsTest.java
git commit -m "Agent conventions: registry rows for Codex, Cursor, Copilot, Goose, Amp, Kiro, Windsurf"
```

---

### Task 2: SKILL.md frontmatter guard test

**Files:**
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentSkillFrontmatterTest.java` (create)

**Interfaces:**
- Consumes: the shipped skill resources under `/org/hkijena/jipipe/api/acp/context/skills/<id>/SKILL.md` (the same classpath prefix `AcpAgentContextProvisioner.SKILL_RESOURCE_PREFIX` reads) and `AcpAgentContextProvisioner.SKILL_IDS` for the id list.
- Produces: nothing (a guard test only).

- [ ] **Step 1: Write the test** (it pins EXISTING correct behavior, so it is green on arrival; the point is that future skill edits cannot silently break the standard agents rely on):

For every id in `AcpAgentContextProvisioner.SKILL_IDS`: read `/org/hkijena/jipipe/api/acp/context/skills/<id>/SKILL.md` from the classpath; parse the YAML frontmatter (the block between the first `---` line and the next `---` line); assert (a) the frontmatter contains exactly the keys `name` and `description` (no `allowed-tools`, `paths`, `user-invocable`, `metadata`), (b) `name` equals the skill id, (c) the description is non-blank and at most 1024 characters. Fail with a message naming the skill id and the violation.

- [ ] **Step 2: Run test to verify it passes**

Run: `mvn -pl jipipe-core test -Dtest=AcpAgentSkillFrontmatterTest -Dsurefire.failIfNoSpecifiedTests=false -o`
Expected: PASS (green on arrival: current descriptions are 95 to 147 characters, no agent-only fields)

- [ ] **Step 3: Commit**

```bash
git add jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentSkillFrontmatterTest.java
git commit -m "Agent skills: pin SKILL.md frontmatter to the standard"
```

---

### Task 3: Full verification

- [ ] **Step 1: Clean stale reports, run the core suite**

Run: `rm -rf jipipe-core/target/surefire-reports && mvn -pl jipipe-core test -o -q`
Expected: exit 0

- [ ] **Step 2: Dash check over the round's diff**

Run: `git diff $(git log --format=%H -1 --skip=2) -- . | grep -cP "\x{2013}|\x{2014}" || true` (the two commits of this plan only)
Expected: 0
