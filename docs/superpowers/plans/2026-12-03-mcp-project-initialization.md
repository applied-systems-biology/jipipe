# MCP Project Initialization Gate Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** External MCP agents get redirected to an `initialize_project` operation that provisions the same agent context (instruction file block + skills) an ACP session open writes, plus two minors: bulk permission buttons and removal of the noop Auto-start setting.

**Architecture:** New Meta operations `initialize_project` (required `agent` enum parameter) and `list_supported_agents` in `api/automation/operations/`, provisioned through the existing `AcpAgentContextProvisioner` with a static supported-agent list added to `AcpAgentConventions`. The enforcement gate lives in `JIPipeDesktopMCPIntegration.execute` behind a new `enforce-project-initialization` setting (default on) with an in-memory per-instance initialized set.

**Tech Stack:** Java 21, Maven multi-module, Jackson, JUnit 5 (headless tests only).

**Spec:** `docs/superpowers/specs/2026-12-03-mcp-project-initialization-design.md`

## Global Constraints

- No em dashes or en dashes anywhere in code, Javadoc, comments, or user-facing strings (AGENTS.md). Plain hyphens only.
- Registration/operation ids are stable string literals, never code-derived.
- Registration ids and JSON keys snake_case; schema parameters via `AutomationSchemaSpec` (the `agent` parameter is REQUIRED - user decision).
- Tests: non-trivial logic only, headless; no Swing structure/UI tests (AGENTS.md policy). `jipipe-core` tests need `JIPipe.ensureInstance()` in `@BeforeAll` and must keep the `ImageJLegacyPatcherLauncherSessionListener` intact.
- Verify test runs by exit code or surefire summary, never grepped `-q` output (AGENTS.md, incident 2026-12-03).
- Follow the `SkillOperations` pattern for operations files (static inner classes, `getId`/`getDescription`/`getSchemaSpec`/`getCategory`/`isReadOnly`/`execute`).

## Review Focus

- An agent calls `initialize_project` without `agent`: schema validation must reject it (required + enum), never silently provisioning GENERIC. Pinned by the schema test in Task 2.
- Instructions go stale after a JIPipe update: a re-initialization must replace the managed block content. Pinned by the refresh test in Task 2.
- Unsaved project: initialization must fail with a save-first error, never scatter files into the temporary base directory (`AcpAgentContextDirectories.contextDirectory` falls back to it; the operation must check `getWorkDirectory()` itself). Pinned in Task 2.
- Unknown agent id must fail with the supported list, not fall back silently. Pinned in Task 1.
- The gate must never redirect `initialize_project` itself (agent deadlock). Pinned by the pure `isInitializationRequired` test in Task 2.

---

### Task 1: Supported-agent registry in `AcpAgentConventions`

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentConventions.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentConventionsTest.java`

**Interfaces:**
- Produces: `record SupportedAgent(String id, String displayName, AcpAgentConventions conventions)`, `public static final List<SupportedAgent> SUPPORTED_AGENTS`, `public static AcpAgentConventions forSupportedAgentId(String id)` - consumed by Task 2.

- [ ] **Step 1: Write the failing tests** in `AcpAgentConventionsTest`

```java
@Test
void supportedAgentsResolveTheirConventions() {
    for (AcpAgentConventions.SupportedAgent agent : AcpAgentConventions.SUPPORTED_AGENTS) {
        assertEquals(agent.conventions(), AcpAgentConventions.forSupportedAgentId(agent.id()),
                agent.id() + " must resolve its own conventions");
    }
}

@Test
void supportedAgentIdsAreStable() {
    assertEquals(List.of("opencode", "claude", "gemini", "kiro", "windsurf", "generic"),
            AcpAgentConventions.SUPPORTED_AGENTS.stream().map(AcpAgentConventions.SupportedAgent::id).toList());
}

@Test
void unknownSupportedAgentIdFailsWithTheList() {
    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
            () -> AcpAgentConventions.forSupportedAgentId("does-not-exist"));
    assertTrue(e.getMessage().contains("generic"), "the error must name the supported ids");
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn test -pl jipipe-core -Dtest=AcpAgentConventionsTest`
Expected: FAIL (symbols missing / compile error)

- [ ] **Step 3: Implement** in `AcpAgentConventions.java`

Below the existing convention constants: the `SupportedAgent` record; `SUPPORTED_AGENTS` with exactly the ids `opencode` (OpenCode, OPENCODE), `claude` (Claude Code, CLAUDE), `gemini` (Gemini CLI, GEMINI), `kiro` (Kiro CLI, KIRO), `windsurf` (Windsurf, WINDSURF), `generic` (Generic, GENERIC); `forSupportedAgentId` does an exact id match over `SUPPORTED_AGENTS` and throws `IllegalArgumentException` naming all supported ids otherwise (never a silent fallback). Javadoc: this is the MCP-side id list (over ACP the agent is known; over MCP the agent states its id).

- [ ] **Step 4: Run test to verify it passes**

Run: `mvn test -pl jipipe-core -Dtest=AcpAgentConventionsTest`
Expected: PASS (all tests of the class)

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentConventions.java jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentConventionsTest.java
git commit -m "feat(#1427): supported-agent registry in AcpAgentConventions"
```

### Task 2: `ProjectInitializationOperations` (both operations + redirect result)

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/ProjectInitializationOperations.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/operations/ProjectInitializationOperationsTest.java`

**Interfaces:**
- Consumes: Task 1's `SUPPORTED_AGENTS`/`forSupportedAgentId`; `AcpAgentContextProvisioner.provision(Path, AcpAgentConventions, Map<String,Path>)`; `AcpAgentContextDirectories.namedUserPaths(project)`; `AcpAgentContextProvisioner.SKILL_IDS`; markers `BEGIN_MARKER`/`END_MARKER`.
- Produces: `public static final String INITIALIZE_PROJECT_ID = "initialize_project"`, `public static JsonNode initializationRequiredResult()`, `public static boolean isInitializationRequired(boolean enforce, String operationId, String projectKey, java.util.Set<String> initializedKeys)` - consumed by Task 3. Operations registered in Task 3.

**Exact user-facing copy (verbatim, plain hyphens):**

- Redirect message: `"This project is not initialized for MCP access. Call the initialize_project operation first: its required agent parameter selects the context conventions for your client (list_supported_agents lists the valid values). Initialization writes the managed JIPipe instruction block and the agent skills into the project directory and reports where to work."`
- Unsaved-project error: `"The project is not saved: save the project file first, then run initialize_project again"`
- Unknown agent error: `"Unknown agent '<id>'. Supported agents: <ids joined by ', '>"` (built by `forSupportedAgentId`)
- Init result `message`: `"Initialization complete. Work from the project directory '<projectDirectory>'. Read '<instructionFile>' and follow its managed JIPipe block: it routes your request to the skills provisioned under '<skillRoot>' (also available via the MCP operations list_skills and load_skill). Re-run initialize_project after a JIPipe update to refresh the instructions."`

- [ ] **Step 1: Write the failing tests** in `ProjectInitializationOperationsTest`

Mirror `ProvisionedSkillsServedOverMcpTest`: `JIPipe.ensureInstance()` in `@BeforeAll`, `new JIPipeProject()` + `project.setWorkDirectory(workDir)`, context via `new AutomationContext(project, "test", new JIPipeProgressInfo(), new InstrumentationEventBus(), new InstrumentationJobManager(eventBus, "test"))`, direct `new ProjectInitializationOperations.InitializeProject().execute(ctx, params)`.

1. `freshProvisionWritesInstructionFileAndSkills(@TempDir Path workDir)` - execute with `agent=generic`; assert `AGENTS.md` exists in `workDir` and contains `BEGIN_MARKER`, `END_MARKER`, and `"## JIPipe project context"`; assert all seven `SKILL_IDS` exist as `.agents/skills/<id>/SKILL.md`; assert result fields: `agent` == `"generic"`, `project_directory`/`instruction_file`/`skill_root` absolute paths under `workDir`, `skills` array equals `SKILL_IDS`, `message` contains `workDir` root path.
2. `staleManagedBlockIsReplaced(@TempDir Path workDir)` - run init (generic), then rewrite the text between the markers to `"STALE-CONTENT"` (splice by markers, keep the rest), run init again; assert the file no longer contains `STALE-CONTENT` and contains the current block line `"load the 2-3 skills your request touches"`; assert content outside the block (`"USER-NOTE"`, written before the first init) survives.
3. `agentChoosesTheConventions(@TempDir Path workDir)` - execute with `agent=claude`; assert `CLAUDE.md` exists and `AGENTS.md` does not, `.claude/skills/<7>/SKILL.md` exist, result `agent` is `"claude"` and `instruction_file` ends with `CLAUDE.md`.
4. `unsavedProjectFailsWithSaveFirstError()` - `new JIPipeProject()` without work directory; `assertThrows(IllegalArgumentException.class, ...)`, message contains `"not saved"`.
5. `listSupportedAgentsReturnsTheRegistry()` - execute `ListSupportedAgents`; assert array size 6, ids contain `"generic"`, each entry has non-empty `id`, `name`, `instruction_file`, `skill_root`; the `claude` entry's `instruction_file` is `"CLAUDE.md"`, the `generic` entry's `skill_root` is `".agents/skills"`.
6. `schemaRequiresAgentWithTheSupportedEnum()` - on `InitializeProject`: `getSchemaSpec().toJsonSchema()` has `required` containing `"agent"`, `properties.agent.enum` equal to the six supported ids; `initializationRequiredResult()` has `initialization_required` == true, `next` == `"initialize_project"`, non-empty `message`.
7. `gateDecisionExemptsInitializationItself()` - `isInitializationRequired(true, "initialize_project", "k", Set.of())` is false; `isInitializationRequired(true, "query_graph", "k", Set.of())` is true; with `"k"` in the set false; with `enforce=false` false.

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn test -pl jipipe-core -Dtest=ProjectInitializationOperationsTest`
Expected: FAIL (class missing / compile error)

- [ ] **Step 3: Implement** `ProjectInitializationOperations.java`

Follow `SkillOperations` structure. `ListSupportedAgents`: id `"list_supported_agents"`, Meta, read-only, no schema override (interface default), returns an array of `{id, name, instruction_file, skill_root}` from `SUPPORTED_AGENTS` (instruction file and skill root are the convention's relative values, e.g. `"CLAUDE.md"`, `".agents/skills"`). `InitializeProject`: id `INITIALIZE_PROJECT_ID`, Meta, `isReadOnly()` true (permission-defaults Allow; Javadoc states it writes only managed block content and skill files, preserving user content), schema `AutomationSchemaSpec.object().enumeration("agent", "The agent whose context conventions to provision, as reported by list_supported_agents (generic for agents without their own conventions)", <supported ids>).required().build()`. `execute`: fail on `ctx.getProject() == null || ctx.getProject().getWorkDirectory() == null` with the unsaved error; resolve conventions via `forSupportedAgentId(params.get("agent").asText())`; `provision(project.getWorkDirectory(), conventions, AcpAgentContextDirectories.namedUserPaths(project))`; return `{agent, project_directory, instruction_file, skill_root, skills, message}` (absolute path strings via `toAbsolutePath()`). Static helpers `initializationRequiredResult()` and `isInitializationRequired(enforce, operationId, projectKey, initializedKeys)` = `enforce && !INITIALIZE_PROJECT_ID.equals(operationId) && (projectKey == null || !initializedKeys.contains(projectKey))` with Javadoc naming the deadlock the exemption prevents.

- [ ] **Step 4: Run test to verify it passes**

Run: `mvn test -pl jipipe-core -Dtest=ProjectInitializationOperationsTest`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/ProjectInitializationOperations.java jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/operations/ProjectInitializationOperationsTest.java
git commit -m "feat(#1427): initialize_project and list_supported_agents operations"
```

### Task 3: Registration + enforcement gate

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/automation/AutomationPlugin.java` (near the `list_skills`/`load_skill` registrations, line ~164)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/automation/JIPipeDesktopMCPIntegration.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/automation/settings/MCPApplicationSettings.java`

**Interfaces:**
- Consumes: Task 2's `INITIALIZE_PROJECT_ID`, `initializationRequiredResult()`, `isInitializationRequired`.
- Produces: `MCPApplicationSettings.isEnforceProjectInitialization()` (parameter id `"enforce-project-initialization"`, default `true`).

- [ ] **Step 1: Register the operations** in `AutomationPlugin.register()`

```java
registerAutomationOperation("list_supported_agents", new ProjectInitializationOperations.ListSupportedAgents());
registerAutomationOperation("initialize_project", new ProjectInitializationOperations.InitializeProject());
```

- [ ] **Step 2: Add the setting** to `MCPApplicationSettings`

```java
private boolean enforceProjectInitialization = true;

@SetJIPipeDocumentation(name = "Enforce project initialization",
        description = "When enabled (default), MCP operations that target a project are redirected to the "
                + "initialize_project operation until the project was initialized: initialization provisions the "
                + "agent instruction block and the agent skills into the project directory and reports where to "
                + "work. Disable to let agents operate without initialization.")
@JIPipeParameter("enforce-project-initialization")
public boolean isEnforceProjectInitialization() { ... }
@JIPipeParameter("enforce-project-initialization")
public void setEnforceProjectInitialization(boolean enforceProjectInitialization) { ... }
```

- [ ] **Step 3: Add the gate** in `JIPipeDesktopMCPIntegration`

Add field `private final Set<String> initializedProjects = ConcurrentHashMap.newKeySet();` (import `java.util.concurrent.ConcurrentHashMap`; `execute` runs on the endpoint thread and the EDT). In `execute(...)` (line ~545), after the `window`/`contextKey` resolution and before building the `AutomationContext`:

```java
if (window != null && ProjectInitializationOperations.isInitializationRequired(
        MCPApplicationSettings.getInstance().isEnforceProjectInitialization(),
        operationId, contextKey, initializedProjects)) {
    return ProjectInitializationOperations.initializationRequiredResult();
}
```

and after the successful registry dispatch, when `INITIALIZE_PROJECT_ID.equals(operationId) && contextKey != null`: `initializedProjects.add(contextKey)`. Update the class Javadoc with one sentence on the gate.

- [ ] **Step 4: Verify compile and existing MCP tests**

Run: `mvn test -pl jipipe-core -Dtest='ProvisionedSkillsServedOverMcpTest,AcpAgentContextShipSetTest'`
Expected: PASS (no behavior change without the setting read; the gate is Swing-adjacent and untested per policy)

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/plugins/automation/AutomationPlugin.java jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/automation/JIPipeDesktopMCPIntegration.java jipipe-core/src/main/java/org/hkijena/jipipe/plugins/automation/settings/MCPApplicationSettings.java
git commit -m "feat(#1427): enforce project initialization in the MCP dispatch"
```

### Task 4: Auto-start removal

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/automation/settings/MCPApplicationSettings.java`
- Modify: `jipipe-launcher/src/main/java/org/hkijena/jipipe/launcher/commands/GuiCommand.java`
- Modify: `AGENTS.md` (MCP section: "or `MCPApplicationSettings.autoStart`/`enable` is set")
- Check: `jipipe-launcher/src/test/java/org/hkijena/jipipe/launcher/commands/McpCliOptionsTest.java` (autoStart mention is comment-only)

**Interfaces:**
- Consumes: the setting from Task 3 (unchanged here); removes `isAutoStart()` from the launch gate.

- [ ] **Step 1: Remove Auto-start** (user decision: noop - launch already starts the layer when `enable` is set)

Delete the `autoStart` field and its `@JIPipeParameter` pair from `MCPApplicationSettings`; drop `isAutoStart()` from `GuiCommand.isMcpStartRequested()` (line ~195, keep `mcpOptions.requested() || isEnable()`); update the auto-start mentions in the `GuiCommand` Javadoc (lines ~111, ~187, ~383, ~511), the class Javadoc of `MCPApplicationSettings` (line ~36), and `AGENTS.md`'s MCP section.

- [ ] **Step 2: Sweep for leftovers**

Run: `grep -rn "autoStart\|isAutoStart\|auto-start\|Auto-start" --include='*.java' --include='*.md' jipipe-core jipipe-launcher jipipe-desktop AGENTS.md`
Expected: only unrelated matches (e.g. `JIPipeAIServiceComponent` model auto-start); update any MCP-related stragglers. Also grep tests for `auto-start` and update `McpCliOptionsTest`'s comment (line ~43) if it still names autoStart.

- [ ] **Step 3: Verify**

Run: `mvn test -pl jipipe-launcher` then `mvn compile -pl jipipe-core`
Expected: exit 0; launcher tests pass (settings sheet structure test tolerates the removed parameter - confirm via surefire summary)

- [ ] **Step 4: Commit**

```bash
git add -A
git commit -m "feat(#1427): enforce-project-initialization setting; remove noop Auto-start"
```

### Task 5: Permission table bulk buttons

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/automation/JIPipeDesktopMCPPermissionsEditorUI.java`

**Interfaces:**
- Consumes: existing `apply()` write path and `reloading` guard.

- [ ] **Step 1: Add the button row** in `initialize()`

A `JPanel` with `FlowLayout(FlowLayout.LEFT, 8, 0)` between table and hint (`BorderLayout.NORTH`), text-only buttons (no icons, no fixed sizes - AGENTS.md sizing rule): `"Allow all"`, `"Ask all"`, `"Reset"`. Each calls a new `private void applyBulk(AutomationPermissionState state)`: set `reloading = true`, loop all rows, skip section rows, `model.setValueAt(state == null ? DEFAULT_LABEL : state.name(), row, 1)`, then `reloading = false; apply();` (one write through the parameter access, live service update included). Update the class Javadoc with one sentence on the bulk actions.

- [ ] **Step 2: Verify**

Run: `mvn compile -pl jipipe-core`
Expected: exit 0 (no Swing tests per policy; the user eye-verifies the settings page)

- [ ] **Step 3: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/automation/JIPipeDesktopMCPPermissionsEditorUI.java
git commit -m "feat(#1427): Allow all, Ask all, and Reset buttons for the MCP permission table"
```

### Task 6: Full verification

- [ ] **Step 1: Run the affected test classes and the full core suite**

Run: `mvn test -pl jipipe-core` then `mvn test -pl jipipe-launcher`
Expected: exit 0 on both; confirm via surefire summary (no skipped-by-error silence)

- [ ] **Step 2: Deferred-minors check**

Review the branch diff for deferred minors accumulated during implementation; fix them before declaring done (AGENTS.md deferred-minors policy).

- [ ] **Step 3: Push and open the merge request**

Push `1427-mcp-project-initialization-gate`, open the MR against `master` titled `Resolve #1427: MCP project initialization gate` (branch naming and MR flow per repo convention), and comment on work item 1427 with the implementation summary. The MR description lists the three deliverables (init gate + operations, permission bulk buttons, Auto-start removal) and the verification results.
