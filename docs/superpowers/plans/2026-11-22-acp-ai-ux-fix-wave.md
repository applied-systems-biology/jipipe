# ACP AI UX Fix Wave Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fix the user's 15-point AI/ACP list: a simple agent picker (no inline install, remembers the last agent, searchable, fixed-size dialog), a permanent Java debug agent with slash commands, Node.js tracked through a registered "External software" environment, HTTP redirects, no lingering install-error dialogs, a consolidated panel header with title-first session lists, a restructured settings tree (AI root: Setup + MCP; new Embedding category), capability cards with working icons and no jargon, an agents section with per-state action buttons and uninstall, and chat model/mode switching with context-usage display.

**Architecture:** All changes are inside `jipipe-core`. Engine-level fixes land in `api/acp` (installer, catalog, runtime, session manager, a new `AcpDebugAgent`); UI fixes land in `desktop/app/ai/assistant`, `desktop/app/chat/ui`, and `desktop/app/settings/ai`. Node.js becomes a registered environment (`plugins/nodejs`, modeled on the ORAS CLI environment) with its override in a new "External software" settings category and a system-detection setup tool. The debug agent is a Java subprocess spawned with the same JVM (`java.home` + curated classpath + `@argfile`, the established MCP broker/embedding server pattern), so no external tooling and no PATH lookups are involved. Chat selectors drive the ACP `session/set_mode` and `session/set_config_option` requests through the existing background-job executor.

**Tech Stack:** Java 21, Swing, Maven, ACP SDK 0.81.0 (`com.agentclientprotocol.sdk`), Jackson, JUnit 5.

**Spec:** The user's fix list (recovered verbatim from the session record; this is the spec this plan argues from):

1. "Choose an agent" dialog: height is calculated? Why. No dialog does this. Adapt agents.md as needed. (agents.md already amended; the dialog fix is Task 5.)
2. "Choose an agent" dialog: all these "Install" and other options, way too complicated. New session remembers the last agent, otherwise asks or if none is ready asks user via dialog to go to settings and set it up. No inline-install. Button becomes split button, so user gets the option to choose the agent.
3. [Image 1] Needless two rows and the weird "ACP client: blocked" message.
4. "Choose an agent" lacks a search.
5. Add mock agent (debug agent) as permanent addition and it should actually test everything and give info on how to use it. It should also test choice tool (user selects one of the options or gives custom response). I suggest / commands with /help showing what is available. Includes triggering mcp.
6. I tried installing something from "Choose an agent". Errored out. Now every time I open the dialog the error appears.
7. Choose an agent dialog: scrollbar scrolls slowly vertically.
8. Settings page has two AI [Image 3]. Plan said: "AI" root, then "Setup", "MCP".
9. Setup: [Image 4] missing icons.
10. AI settings (old page): currently only has "Override embedding model" and "Enable AI functionality". One can move into the setup page (will be always present) and the other moves into a new dedicated category "Embedding".
11. [Image 5] Very visually unpleasant. Why not have buttons for everything saying "Install"/"Uninstall"/"Unavailable" (sorted accordingly, not alphabetic, but installed first, then available ones, then unavailable ones).
12. "Requires node" -> this machine HAS node, so obviously something wrong with the detection. `which node` = `/home/ruman/.nvm/versions/node/v24.13.0/bin/node`.
13. Even the setups triggered from settings retrigger the error. Very weird.
14. Session list: Currently prominently displays the agent used and an internal id. User does not care about this. They care about the title (initialized with "New session"). Agent is secondary info.
15. Agent chat: unable to switch out model the agent uses, see context. Design-wise we can take a lot from openchamber - this is what users expect!

"Fix all of those first then there will be another round."

## Global Constraints

- No em dashes (U+2014) or en dashes (U+2013) in code, Javadoc, comments, or user-facing strings; use a hyphen, colon, comma, or period.
- Registration ids (launch config ids, setting ids, sheet ids, parameter keys) are stable string literals, never code-derived.
- Never hardcode text-derived pixel sizes; measure. Dialogs and windows are exempt: size them like every other app dialog (a sensible fixed size or a proportion of the screen, with scroll panes for overflow), never from measured content or row counts.
- Tests cover non-trivial logic only. No Swing UI structure tests (tab order, visibility, layout). Registry tests assert presence, not exact counts.
- Error and message dialogs go through `JIPipeDesktopDialogs` (never `JOptionPane`, never ownerless modeless `UIUtils.showErrorDialog`), parented to a real component so they cannot linger behind a modal dialog.
- Swing on the EDT only; blocking ACP calls (open, prompt, set mode/config, install, uninstall) on `AcpAgentRuntime.getExecutor()` background jobs.
- Every dialog disposes on close (no hide-on-close accumulation).
- The debug agent must never crash JIPipe: every failure (no MCP layer, a dead broker, malformed input) degrades to a chat message.

## Review Focus

- A refreshed catalog cache drops an agent a saved session still references: the session list row and chat subtitle must fall back to the raw launch config id (readable), never crash or render null. Pinned by the `agentDisplayName` test in Task 6.
- A real agent advertises neither modes nor config options (most agents today): the chat toolbar shows no selectors at all, never an empty combo box. Pinned by the `modelOptionOf` null-list cases in Task 10; the no-combo rendering itself is UI (no test per policy).
- An agent sends a `usage_update` with a null size: the context label shows the used amount alone, never divides by zero. Pinned by the `format(12345, null)` case in Task 11.
- `npx` exists only under a version-manager directory (`~/.nvm/...`): the Node.js environment chain (override, then system detection) must resolve it and the launch config must carry the absolute path so the spawn succeeds; if Node is nowhere the row reports "unavailable" and builds no config. Pinned by the `NodeJsResolutionTest` and `AcpAgentInstallerTest` tests in Task 2.
- Picker opened on first start with no catalog cache and no network: guidance state with an "Open AI settings" action, never a network fetch or a blocking call on the EDT. UI behavior (no test per policy); verify by hand with a wiped cache file.

---

### Task 1: Follow HTTP redirects in the catalog fetch and the archive download

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentCatalog.java:244` (`fetch`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentInstaller.java:267` (`download`)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentCatalogTest.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentInstallerTest.java`

**Interfaces:**
- Consumes: existing `AcpAgentCatalog.fetch(URI, Path, Duration, JIPipeProgressInfo)` and `AcpAgentInstaller.install(entry, Path userDir, JIPipeProgressInfo)` signatures (unchanged).
- Produces: both HTTP clients use `HttpClient.Redirect.NORMAL`. No signature changes.

- [ ] **Step 1: Write the failing redirect tests**

In `AcpAgentCatalogTest`, add `fetchFollowsRedirects()`: start a `com.sun.net.httpserver.HttpServer` on an ephemeral port with `/registry` responding 302 and `Location: /registry-final`, and `/registry-final` returning a minimal valid registry body `{"agents":[{"id":"test-agent","name":"Test Agent","version":"1.0","distribution":{"binary":{"linux-x86_64":{"archive":"http://example.invalid/a.tar.gz","cmd":"agent","sha256":"x"}}}}]}`. Call `AcpAgentCatalog.fetch(URI.create("http://localhost:<port>/registry"), null, Duration.ofSeconds(5), null)` and assert the returned list has one entry with id `test-agent`.

In `AcpAgentInstallerTest`, add `downloadFollowsRedirects()`: same two-endpoint server where the final endpoint returns a tiny valid tar.gz byte array (build in-test with `ArchiveUtils` or a precomputed byte blob) and sha256 computed from the bytes; call the installer path through a catalog entry whose `archive` points at the redirecting URL and assert `install(...)` returns the located command file. (Reuse the existing test's helpers for building entries and archives if present.)

- [ ] **Step 2: Run tests to verify they fail**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='AcpAgentCatalogTest,AcpAgentInstallerTest'`
Expected: the two new tests FAIL with "HTTP 302" (the current code throws on non-200).

- [ ] **Step 3: Set the redirect policy on both clients**

In `AcpAgentCatalog.fetch` and `AcpAgentInstaller.download`, change the builder to `HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NORMAL).build()`. Nothing else changes.

- [ ] **Step 4: Run tests to verify they pass**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='AcpAgentCatalogTest,AcpAgentInstallerTest'`
Expected: PASS (all tests in both classes).

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentCatalog.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentInstaller.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentCatalogTest.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentInstallerTest.java
git commit -m "fix(#1376): ACP catalog and agent downloads follow HTTP redirects (spec 6: the GitHub release 302 broke installs)"
```

---

### Task 2: Track Node.js in a registered environment with an "External software" settings category

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/nodejs/NodeJsEnvironment.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/nodejs/OptionalNodeJsEnvironment.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/nodejs/NodeJsEnvironmentList.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/nodejs/setup/NodeJsEnvironmentFromSystemSetupTool.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/settings/application/JIPipeDesktopExternalSoftwareApplicationSettings.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/settings/StandardSettingsPlugin.java` (register the environment and the sheet)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentInstaller.java:209-249` (`launchConfigFor` npx branch)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentInstallerTest.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/plugins/nodejs/NodeJsResolutionTest.java` (new)

**Interfaces:**
- Pattern source (copy, do not invent): `OrasEnvironment` + `OptionalOrasEnvironment` (`plugins/artifacts/oras/`), the `oras-cli-environment` parameter in `JIPipeArtifactApplicationSettings.java:110-118`, `PythonEnvironmentFromSystemSetupTool.detectPythonExecutables` (`plugins/python/setup/`, the PATH plus well-known-dirs detection and the pick-or-browse dialog), and `CorePythonPlugin.registerArtifactEnvironment` (`CorePythonPlugin.java:80-90`).
- Produces:
  - `NodeJsEnvironment extends JIPipeProcessArtifactEnvironment`: `public static final String ENVIRONMENT_ID = "node-js"`; tracks the node executable (`executable-path`); `public Path resolveNpx()` returns the npx launcher next to the tracked node executable (`bin/npx` on POSIX when node is in a `bin` directory, `npx` sibling otherwise, `npx.cmd` on Windows), or null; `getNonArtifactIcon()` returns the Node.js icon.
  - `NodeJsEnvironmentFromSystemSetupTool implements JIPipeEnvironmentSetupTool`: `static List<Path> detectNodeExecutables()` scans `PATH` plus the well-known directories (`$HOME/.nvm/versions/node/*/bin` every version, `$HOME/.local/bin`, `$HOME/.cargo/bin`, `/usr/local/bin`, `/opt/homebrew/bin`, `$HOME/.npm-global/bin`, `/usr/bin`, `/bin`), then shows the pick-or-browse dialog exactly like the Python tool; `static List<Path> detectNodeExecutables(List<Path> searchDirs)` is the injectable core (test seam).
  - `NodeJsEnvironments.resolveNodeExecutable()` (static, on the environment class or a sibling util): the resolution chain, override first then system: when the settings sheet's `OptionalNodeJsEnvironment` is enabled and its `resolveNpx()` is non-null, return it; otherwise the first `detectNodeExecutables()` hit's derived npx; null when nothing resolves.
  - `JIPipeDesktopExternalSoftwareApplicationSettings`: id `org.hkijena.jipipe:external-software`, category `"External software"` (its own `CATEGORY` constant), icon an existing 16 px action icon, holds `@JIPipeParameter("node-js-environment")` `OptionalNodeJsEnvironment` (documented like `oras-cli-environment`: "Allows to override the Node.js runtime that JIPipe uses, for example for ACP package agents").
  - Registration in `StandardSettingsPlugin.register()`: `registerEnvironment("node-js", JIPipeEnvironmentArchetype.Managed, NodeJsEnvironment.class, OptionalNodeJsEnvironment.class, NodeJsEnvironmentList.class, "Node.js", "...", icon, new NodeJsEnvironmentFromSystemSetupTool())` (no artifact query: JIPipe does not distribute Node) and `registerApplicationSettingsSheet(new JIPipeDesktopExternalSoftwareApplicationSettings())`.
  - `AcpAgentInstaller.launchConfigFor(AcpAgentCatalogEntry, Path, Path)` overload: the third parameter is the resolved npx path (test seam); the two-arg overload delegates with `NodeJsEnvironments.resolveNodeExecutable()`. The `npx` branch uses it as the command (absolute path); when null, returns null (unchanged contract). The `uvx` branch is unchanged this wave (uv is not tracked yet; it and Git are the future additions to the same sheet).
- Consumes: nothing new.

- [ ] **Step 1: Write the failing resolution tests**

`NodeJsResolutionTest` (pure filesystem and statics, no Swing):
- `detectNodeExecutablesFindsExecutableInSearchDirs()`: temp dir with an executable `node`; `detectNodeExecutables(List.of(tempDir))` returns it; non-executable and blank names yield nothing.
- `resolveNpxDerivesSiblingOfNode()`: temp tree `bin/node` (executable) plus `bin/npx`; a `NodeJsEnvironment` with executable-path set to `bin/node` returns `bin/npx` from `resolveNpx()`; a node without an npx sibling yields null.
- `resolveChainPrefersOverrideThenSystem()`: with the settings override enabled and pointing at a temp node, `NodeJsEnvironments.resolveNodeExecutable(searchDirs)` returns its derived npx; with the override disabled it falls back to `detectNodeExecutables(searchDirs)`; with neither it is null. (Make the chain's search dirs injectable the same way as detection.)

In `AcpAgentInstallerTest`: `launchConfigForUsesNodeEnvironmentNpx()`: build an `npx` catalog entry (existing helper), call the three-arg overload with a temp npx path, assert `config.getCommand()` equals that path; the null path yields a null config.

- [ ] **Step 2: Run tests to verify they fail**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='NodeJsResolutionTest,AcpAgentInstallerTest'`
Expected: FAIL (classes and overload missing).

- [ ] **Step 3: Implement the environment, the sheet, and the resolution**

Implement per Interfaces, copying the ORAS/Python patterns; wire the `npx` branch of `launchConfigFor` through the three-arg overload; register environment and sheet in `StandardSettingsPlugin`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='NodeJsResolutionTest,AcpAgentInstallerTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/plugins/nodejs \
        jipipe-core/src/main/java/org/hkijena/jipipe/plugins/settings \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentInstaller.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/plugins/nodejs/NodeJsResolutionTest.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentInstallerTest.java
git commit -m "feat(#1376): track Node.js as a registered environment with an External software settings category; ACP package agents launch the tracked npx (spec 12)"
```

---

### Task 3: Show install errors as parented modal dialogs (no more lingering error windows)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/AcpAgentInstallRunner.java:85-95` (the catch block)

(The agent picker also calls `AcpAgentInstallRunner`; its call site is removed in Task 5. This task changes only the shared dialog.)

**Interfaces:**
- Consumes: `JIPipeDesktopDialogs.error(Component parent, String title, String message, Throwable cause)` (existing).
- Produces: `AcpAgentInstallRunner.installAsync` shows one parented modal error dialog on failure. No signature changes.

- [ ] **Step 1: Replace the error dialog call**

In the catch path's EDT lambda, replace
`if (workbench != null) { UIUtils.showErrorDialog(workbench, parent, error); }`
with
`JIPipeDesktopDialogs.error(parent, "Agent installation failed", "Installing the agent '" + entry.id() + "' failed: " + error.getMessage(), error);`
Remove the now-unused `UIUtils` and (if unused elsewhere in the file) `JIPipeDesktopWorkbench` imports only after Task 5 has removed the picker's usage; keep parameters unchanged.

Rationale (do not restate in code comments beyond one line): `UIUtils.showErrorDialog` created an ownerless modeless dialog with hide-on-close; the modal picker blocked it, so it survived and reappeared on every picker open (spec 6 and 13). `JIPipeDesktopDialogs.error` is parented, modal (`showAndWait`), and disposes.

- [ ] **Step 2: Verify compile and existing tests**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='AcpAgentInstallerTest'`
Expected: PASS (dialog code has no Swing test per policy).

- [ ] **Step 3: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/AcpAgentInstallRunner.java
git commit -m "fix(#1376): agent install failures show one parented modal dialog (spec 6, 13: ownerless modeless error dialog survived behind the picker)"
```

---

### Task 4: Permanent debug agent as a Java subprocess (no external tooling)

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpDebugAgentProcess.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpDebugAgent.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentRuntime.java:260-288` (`resolveConfigFresh` special case)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/endpoint/MCPBrokerClient.java:717` (`argFileToken`: widen to `public static` for reuse)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpDebugAgentTest.java`

**Interfaces:**
- Pattern source (copy, do not invent): the JVM subprocess spawns of `MCPBrokerClient.buildSpawnCommand` (`MCPBrokerClient.java:681-717`: `java.home` executable, `MCPBrokerClasspath.curate`, `@argfile` tokens) and `EmbeddingServerInstance.buildSpawnCommand`.
- Produces:
  - `AcpDebugAgentProcess` (a plain `main` class, no port server): the ACP agent loop over `System.in`/`System.out` (NDJSON JSON-RPC, one line per message, responses and updates written under a write lock and flushed), implementing `initialize`, `session/new`, `session/load`, `session/prompt`, `session/cancel`, `session/set_mode`, `session/set_config_option`, `session/request_permission` (answered cancelled defensively), and unknown methods with `-32601`. Turn behavior is decided by the prompt's first token (case-insensitive):
    - `/help` streams the command list and the line "Modes and the model selector in the input toolbar are live: switch them and ask again to see the change."
    - `/permission`: the approval flow (tool_call `write_file (test.txt)`, 0.4 s, `session/request_permission` with `allow_once`, `allow_always`, `reject_once`, block on the answer, report the outcome, complete the tool call).
    - `/choice`: a `session/request_permission` with options `opt-a` (allow_once), `opt-b` (allow_always), `opt-c` (reject_once); reports the returned `optionId`, or "cancelled". The `/help` text notes that ACP permission answers can only select an offered option or cancel; free-text answers are not representable in the protocol.
    - `/multi`: three consecutive tool calls started and completed (the collapsed group renders one row).
    - `/slow`: one chunk per second. `/long`: 30 chunks.
    - `/usage`: a `session/update` with `{"sessionUpdate": "usage_update", "used": 12345, "size": 200000}`, then end of turn.
    - `/mcp`: reads `<JIPIPE_USER_DIR>/mcp/discovery.json`; missing file or dead PID streams "The MCP layer is not running. Start it in Settings > AI > Setup (MCP section) and try again."; otherwise POSTs `http://127.0.0.1:<port>/mcp` (`Accept: application/json, text/event-stream`, `Authorization: Bearer <token>` when `<JIPIPE_USER_DIR>/mcp/token` exists, body `tools/list`) with `java.net.http.HttpClient`, parses the SSE or JSON body defensively, streams up to 10 tool names. Every failure degrades to a streamed message, never a crash.
    - Default: greeting chunks prefixed with the current mode and model ("Mode: <mode>, model: <model>. Hello from the debug agent! Send /help for commands.").
  - `session/new` result: `{"sessionId": ..., "modes": {"currentModeId": "chat", "availableModes": [{"id": "chat", "name": "Chat"}, {"id": "plan", "name": "Plan"}]}, "configOptions": [{"type": "select", "id": "model", "name": "Model", "category": "model", "currentValue": "mock-small", "options": [{"value": "mock-small", "name": "Mock Small"}, {"value": "mock-large", "name": "Mock Large"}]}]}`. `session/set_mode` switches the current mode and answers `{}`; `session/set_config_option` accepts only a listed model value and answers with the full `configOptions` list (the `SetSessionConfigOptionResponse` contract).
  - `AcpDebugAgent` (the launch-config side, engine-level, no I/O of its own):
    - `public static final String LAUNCH_CONFIG_ID = "acp:debug-agent"` (stable literal).
    - `public static final String AGENT_NAME = "Debug agent (mock)"`.
    - `public static AcpLaunchConfig launchConfig(Path userDir)`: command = `<java.home>/bin/java`, args = an `@argfile` path whose tokens are `-cp`, `MCPBrokerClasspath.curate(System.getProperty("java.class.path"))`, `AcpDebugAgentProcess.class.getName()` (tokens quoted with the now-public `MCPBrokerClient.argFileToken`), env `JIPIPE_USER_DIR=<userDir>` via `AcpLaunchConfig.setEnv`. Always resolvable: no PATH lookup, no extraction step.
- Consumes: `MCPBrokerClasspath.curate`, `MCPBrokerClient.argFileToken`.

- [ ] **Step 1: Write the failing tests**

`AcpDebugAgentTest`:
- `launchConfigSpawnsThisJvmWithAgentMain()`: temp user dir; `AcpDebugAgent.launchConfig(userDir)`; assert the command equals `java.home`'s `bin/java`, the argfile exists and contains `AcpDebugAgentProcess`, and the env carries `JIPIPE_USER_DIR`.
- `agentProcessServesAcpOverStdio()`: start the process with `new ProcessBuilder(launchConfig command+args)` (env from the config); write `initialize` (protocolVersion 1), read the response line, assert `agentCapabilities.loadSession` is true; `session/new`, assert a `sessionId` arrives; send `session/prompt` with text `hello`, read update lines until the prompt response, assert at least one `agent_message_chunk` arrived and the stop reason is `end_turn`; then `session/cancel` is unnecessary (turn ended); destroy the process. A 10 s per-read timeout guards the test.

- [ ] **Step 2: Run tests to verify they fail**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='AcpDebugAgentTest'`
Expected: FAIL (classes missing).

- [ ] **Step 3: Implement the agent process and the launch config**

Per Interfaces; keep the JSON handling on Jackson (already a dependency). The write lock and flush discipline of the Python mock carry over: one line per message, flushed immediately, updates and responses never interleaved mid-line.

- [ ] **Step 4: Register the special case in the runtime**

In `AcpAgentRuntime.resolveConfigFresh`, before the `LAUNCH_CONFIG_ID_PREFIX` check: `if (AcpDebugAgent.LAUNCH_CONFIG_ID.equals(launchConfigId)) { return AcpDebugAgent.launchConfig(userDir); }` (wrap in try/catch RuntimeException, log, return null).

- [ ] **Step 5: Run tests to verify they pass**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='AcpDebugAgentTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpDebugAgentProcess.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpDebugAgent.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentRuntime.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/endpoint/MCPBrokerClient.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpDebugAgentTest.java
git commit -m "feat(#1376): permanent debug agent as a Java subprocess with slash commands, modes, model option, usage and MCP trigger (spec 5; no external tooling)"
```

---

### Task 5: Agent picker rebuild: fixed dialog, search, no inline install, last-agent memory, split button

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAgentPickerPanel.java` (rewrite of the row model and dialog wiring)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java:198-203, 763-790` (`startNewSessionWithPicker` split into default-start + chooser; fixed dialog size)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAcpSessionListPanel.java:120-131` (split button)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/ai/AIApplicationSettings.java` (new `last-acp-agent` parameter)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAgentPickerRowTest.java` (new; tests the pure row-model functions only)

**Interfaces:**
- Consumes: `AcpDebugAgent.LAUNCH_CONFIG_ID`/`AGENT_NAME`/`launchConfig` (Task 4), `NodeJsEnvironments.resolveNodeExecutable` (Task 2), `SplitButton` (`org.hkijena.jipipe.desktop.commons.components.SplitButton`: `addMenuItem(String, ActionListener)`, `getMainButton()`), `JIPipeDesktopDialogs.choose(Component, String, String, Button...)`.
- Produces:
  - `JIPipeDesktopAIAssistantPanel.startNewSessionDefault()`: EDT entry (the `ai.new-session` shortcut action and the list's split-button main action call this). Resolves `AIApplicationSettings.getInstance().getLastAcpAgent()` through `runtime.resolveConfig`; on a hit starts the session directly; otherwise opens the chooser; when no agent is ready (no catalog config and the debug agent unavailable) shows the guidance dialog and on "Open AI settings" opens `org.hkijena.jipipe:ai-store`.
  - `JIPipeDesktopAIAssistantPanel.startNewSessionWithPicker()`: opens the chooser unconditionally (the split-button menu item and the empty-list path).
  - `AIApplicationSettings.getLastAcpAgent()` / `setLastAcpAgent(String)` persisted as `@JIPipeParameter("last-acp-agent")` (blank default, `@SetJIPipeDocumentation`-documented). `startNewSession(AcpLaunchConfig)` stores `config.getId()`.

- [ ] **Step 1: Write the failing row-model tests**

`JIPipeDesktopAgentPickerRowTest` tests only the static pure functions of the picker (no Swing construction):
- `filterMatchesNameIdAndKindCaseInsensitive()`: `JIPipeDesktopAgentPickerPanel.matchesFilter(entry, "gem")` is true for an entry named "Gemini CLI", true for a query matching the id, false for an unrelated query, true for an empty/blank query.
- `sortPutsDebugAgentFirstThenReadyThenInstallableThenUnavailable()`: build entries (a ready catalog binary entry, an installable binary entry with no install, a package entry whose CLI is missing, plus the debug agent pseudo-entry); assert the order debug, ready, installable, unavailable; ties keep catalog order.
The functions operate on a small row record the panel also renders: `record PickerRow(AcpAgentCatalogEntry entry, boolean debugAgent, JIPipeDesktopAgentListItem.State state, Runnable action)` (action null for non-ready rows).

- [ ] **Step 2: Run tests to verify they fail**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='JIPipeDesktopAgentPickerRowTest'`
Expected: FAIL (functions do not exist).

- [ ] **Step 3: Rebuild the picker panel**

- Row model: replace `agentRow` with `pickerRow(entry)` building `PickerRow`s: the debug agent pseudo-row first (always state READY with a "Start" action: the Java debug agent has no external dependency; meta "built-in"), catalog entries as today but with NO install action (spec 2): READY keeps "Start" (click and button both choose), installable and missing-CLI rows keep only the chip (no button).
- `buildRows(entries)` applies `matchesFilter` (from the search field's document listener; blank shows all) and `sortedRows(...)`; the empty result of a non-blank filter shows the "No agent matches '<query>'" label; the truly empty catalog keeps the existing "Open AI settings" empty card.
- Delete: `installAgent`, the `AcpAgentInstallRunner` import, `MAX_VISIBLE_ROWS`, `getMeasuredDialogSize` (spec 1), and the hostDialog's `setVisible(false)` behavior stays.
- Scroll: `listScroll.getVerticalScrollBar().setUnitIncrement(16)` (spec 7).
- The chooser dialog in `showComponentInDialog`: replace the measured-size branch with a fixed sensible size (480x560, capped at 85 percent of the workbench window's height via `Math.min`), keep the scroll pane, escape listener, and dispose-on-close.

- [ ] **Step 4: Wire the split button and the default-start path**

- `JIPipeDesktopAcpSessionListPanel`: replace the "New session" `JButton` with a `SplitButton` labeled "New session": main action `startNewSessionDefault`; menu items "Choose agent..." (`startNewSessionWithPicker`) and "Open AI settings".
- `JIPipeDesktopAIAssistantPanel`: implement `startNewSessionDefault()` and the guidance dialog per Interfaces: `JIPipeDesktopDialogs.choose(getDesktopProjectWorkbench().getWindow(), "No agent is set up", "No ACP agent is ready. Install one in Settings > AI > Setup.", Button...)` where the "Open AI settings" button opens `org.hkijena.jipipe:ai-store`; keep `startNewSession` storing the last agent id before `openSession`.

- [ ] **Step 5: Run tests to verify they pass**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='JIPipeDesktopAgentPickerRowTest,AcpDebugAgentTest,AcpAgentInstallerTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAgentPickerPanel.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAcpSessionListPanel.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/plugins/ai/AIApplicationSettings.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAgentPickerRowTest.java
git commit -m "feat(#1376): agent picker is a fixed-size searchable chooser without inline install, remembers the last agent, New session is a split button (spec 1, 2, 4, 7)"
```

---

### Task 6: One header row, title-first session list, "New session" default title

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java:512-584, 670-720` (header consolidation, title derivation wiring)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAcpSessionListPanel.java:163-218` (renderer)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionRecord.java` (add `static String deriveTitle(String prompt)`)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpSessionRecordTest.java` (add `deriveTitle` cases)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAgentDisplayNameTest.java` (new; pure name resolution)

**Interfaces:**
- Produces:
  - `AcpSessionRecord.deriveTitle(String prompt)`: first non-blank line of the prompt, whitespace-collapsed, truncated to 48 characters with an added ellipsis character when cut; null/blank yields null.
  - `JIPipeDesktopAcpSessionListPanel.agentDisplayName(List<AcpAgentCatalogEntry> cachedEntries, String launchConfigId)` (static, pure): the debug id maps to `AcpDebugAgent.AGENT_NAME`; a catalog entry whose id matches the stripped `acp:agent:<id>` prefix maps to its name; anything else falls back to the stripped prefix (never null, never the raw prefixed id).
  - The panel header is a single row for both cards: WEST the back button (visible on the chat card only), CENTER a two-line title block (bold line 1: the session title on the chat card, "AI sessions" on the list card; gray line 2: the agent display name + restore badge on the chat card, the open-project session count on the list card), EAST the "Open AI settings" gear. `capabilityChip`, `refreshCapabilityChip`, `stateLabel`, and the resize listener are deleted (spec 3: no more "ACP client: blocked").
- Consumes: the runtime's catalog cache (`AcpAgentCatalog.loadCached`) for agent display names.

- [ ] **Step 1: Write the failing tests**

In `AcpSessionRecordTest` add: `deriveTitleUsesFirstLine()`, `deriveTitleCollapsesWhitespace()`, `deriveTitleTruncatesAt48Chars()`, `deriveTitleNullAndBlankYieldNull()`.

New `JIPipeDesktopAgentDisplayNameTest` (pure statics, no Swing): `agentDisplayName` maps the debug id to `AcpDebugAgent.AGENT_NAME`; maps an id whose stripped prefix matches a cached entry to that entry's name; falls back to the stripped prefix for an id missing from the cache; returns the bare id unchanged for an id without the `acp:agent:` prefix; never returns null.

- [ ] **Step 2: Run tests to verify they fail**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='AcpSessionRecordTest,JIPipeDesktopAgentDisplayNameTest'`
Expected: FAIL (method and helper missing).

- [ ] **Step 3: Implement the title lifecycle and the name helper**

- `AcpSessionRecord.deriveTitle` and the `agentDisplayName` helper per Interfaces (the renderer resolves the cached entries once per refresh via `AcpAgentCatalog.loadCached`).
- `JIPipeDesktopAIAssistantPanel.startNewSession`: pass `"New session"` as the record title (spec 14). In `sendPrompt`, before enqueueing: when the record's title is blank or `"New session"`, set it to `deriveTitle(text)`, call `setProjectModified(true)` and `sessionListPanel.refresh()`.
- Consolidate the header per Interfaces; `updateActiveTitle` fills the title block (line 1 title, line 2 agent name + badge); the chat card's own `chatHeader` row is removed (the back button lives in the panel header).

- [ ] **Step 4: Rework the session list renderer**

`SessionListCellRenderer`: line 1 bold title (unchanged truncation), line 2 gray: the agent display name (resolved per Interfaces) + "  |  " + the existing timestamp. The internal session id is no longer rendered.

- [ ] **Step 5: Run tests to verify they pass**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='AcpSessionRecordTest,JIPipeDesktopAgentDisplayNameTest,JIPipeDesktopAgentPickerRowTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAcpSessionListPanel.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionRecord.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpSessionRecordTest.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAgentDisplayNameTest.java
git commit -m "feat(#1376): single panel header without the capability chip, session list is title-first with the agent as secondary info, new sessions start as New session (spec 3, 14)"
```

---

### Task 7: Settings tree: AI root with Setup and MCP, Embedding category, enable-AI on the Setup page

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/settings/application/JIPipeDesktopAIStoreApplicationSettings.java:58-60` (`getName` "AI" -> "Setup")
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/automation/settings/MCPApplicationSettings.java:166-168` (`getName` "MCP server" -> "MCP")
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/ai/EmbeddingApplicationSettings.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/ai/AIApplicationSettings.java` (drop the embedding parameter and `getEmbeddingModelEnvironment`; add `last-acp-agent` only if Task 5 did not already)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/settings/StandardSettingsPlugin.java:132-133` (absorb the AI feature sheet)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopAISettingsStorePage.java` (add the always-present "Enable AI functionality" toggle)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopCapabilityCard.java:285-307` (Configure deep-links `ai-store` for non-MCP capabilities)
- Modify the five `getEmbeddingModelEnvironment` consumers:
  - `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/JIPipeDesktopAISetupDialog.java:35`
  - `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/monitor/JIPipeDesktopAIMonitorOverviewPage.java:141`
  - `jipipe-core/src/main/java/org/hkijena/jipipe/api/service/components/JIPipeAIServiceComponent.java:290,368`
  - `jipipe-core/src/main/java/org/hkijena/jipipe/api/nodes/database/JIPipeAINodeDatabaseSearch.java:479`

**Interfaces:**
- Produces:
  - `EmbeddingApplicationSettings`: `public static final String ID = "org.hkijena.jipipe:ai-embedding"`; `getName()` "Embedding"; `getCategory()` `"Embedding"` (its own constant `CATEGORY = "Embedding"`); icon `actions/brain.png` (exists in icons-16 and icons-32); owns `@JIPipeParameter("embedding-model")` `OptionalEmbeddingModelEnvironment getOverrideEmbeddingModelEnvironment()` (moved unchanged) and `public EmbeddingModelEnvironment getEmbeddingModelEnvironment()` (the current fallback logic, reading `AIPlugin.DEFAULT_EMBEDDING_ARTIFACT`). `getInstance()` via `JIPipe.getSettings().getById(ID, EmbeddingApplicationSettings.class)`.
  - `AIApplicationSettings` keeps `enable-ai` (and Task 5's `last-acp-agent`); its id and block are unchanged so existing persisted enable-AI values survive.
- Consumes: `JIPipeDesktopSettingsTab.registerAbsorbedSheet(String)` (removes the tree entry, keeps the block and `getInstance()`).

- [ ] **Step 1: Create the Embedding sheet and move the parameter**

Create `EmbeddingApplicationSettings` per Interfaces (copy the parameter pair and `getEmbeddingModelEnvironment` verbatim from `AIApplicationSettings`; category icon and sheet icon `actions/brain.png`).

- [ ] **Step 2: Point the five consumers at the new sheet and absorb the old one**

- Replace `AIApplicationSettings.getInstance().getEmbeddingModelEnvironment()` with `EmbeddingApplicationSettings.getInstance().getEmbeddingModelEnvironment()` in the five call sites.
- Delete the embedding parameter, its getter/setter, and `getEmbeddingModelEnvironment` from `AIApplicationSettings`.
- In `StandardSettingsPlugin.register()` after the store-page registration add `JIPipeDesktopSettingsTab.registerAbsorbedSheet(AIApplicationSettings.ID);` (spec 8, 10: the old AI page's remaining knob is edited on the Setup page; the tree shows Setup and MCP only).

- [ ] **Step 3: Add the enable-AI toggle to the Setup page and rename the tree entries**

- `JIPipeDesktopAIStoreApplicationSettings.getName()` returns `"Setup"`; `MCPApplicationSettings.getName()` returns `"MCP"`.
- In `JIPipeDesktopAISettingsStorePage.pageHeader(...)` add a `JCheckBox` "Enable AI functionality" bound to `AIApplicationSettings.getInstance().isEnableAI()`; on change write `setEnableAI(...)` (the direct-write pattern of `JIPipeDesktopCapabilityInstallDialog.java:200`); the toggle is always rendered regardless of state (spec 10). No AI monitor hook wiring: consumers read the setting live on their next use, as they do today.

- [ ] **Step 4: Fix the Configure deep link**

In `JIPipeDesktopCapabilityCard.createAction`, the AVAILABLE branch opens `"org.hkijena.jipipe:ai-store"` for every capability except `ai:mcp` (which keeps `MCPApplicationSettings.ID`): the absorbed `org.hkijena.jipipe:ai` id is no longer a legal deep-link target.

- [ ] **Step 5: Verify compile and run the registry-sensitive tests**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='AcpMcpPromptGeneratorTest,AcpMcpServerConfigTest'`
Expected: PASS. Then `timeout 1800 mvn compile -pl jipipe-core` for the five edited consumers.
Note in the commit message: the saved embedding-model override resets once because the parameter moved to a new sheet block (accepting the one-time reset is deliberate).

- [ ] **Step 6: Commit**

```bash
git add -A jipipe-core/src/main/java/org/hkijena/jipipe/plugins/ai \
          jipipe-core/src/main/java/org/hkijena/jipipe/plugins/settings \
          jipipe-core/src/main/java/org/hkijena/jipipe/plugins/automation/settings/MCPApplicationSettings.java \
          jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai \
          jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai \
          jipipe-core/src/main/java/org/hkijena/jipipe/api/service/components/JIPipeAIServiceComponent.java \
          jipipe-core/src/main/java/org/hkijena/jipipe/api/nodes/database/JIPipeAINodeDatabaseSearch.java
git commit -m "feat(#1376): settings tree is AI > Setup, MCP plus a dedicated Embedding category; enable-AI lives on the Setup page (spec 8, 10; the saved embedding override resets once because the parameter moved sheets)"
```

---

### Task 8: Capability cards: distinct working icons, compact header, no jargon

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/settings/StandardSettingsPlugin.java:163-170` (capability icon paths)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopCapabilityCard.java:78-119, 246-277` (layout + drop `monoLine`)

**Interfaces:**
- Consumes: existing 32 px icon resources. Chosen paths (verify each exists under `icons/light/icons-32/actions/` before use): `ai:embedding` -> `actions/brain.png`; `ai:mcp` -> `actions/connector-orthogonal.png`; `ai:acp-client` -> `actions/comments.png`; `acp:agent` -> `actions/comments.png`.

- [ ] **Step 1: Verify the icons exist and assign them**

Run: `ls jipipe-core/src/main/resources/org/hkijena/jipipe/icons/light/icons-32/actions/ | grep -E '^(brain|connector-orthogonal|comments)\.png$'` (and the dark set).
Assign the paths in `registerCapabilityDomains` (spec 9: no more "?" icons; every card no longer shares one icon). Substitute a different existing icon if any is missing.

- [ ] **Step 2: Rework the card layout**

In `JIPipeDesktopCapabilityCard`: row 1 is a horizontal panel of the icon tile and the bold name side by side; row 2 the description; row 3 the chip and, when present, the action button on one line (chip then button, left-aligned). Delete `monoLine` and its call (spec 11: no "provides/requires" jargon). The MCP copy-buttons row stays.

- [ ] **Step 3: Verify compile**

Run: `timeout 900 mvn compile -pl jipipe-core`
Expected: BUILD SUCCESS (no Swing test per policy).

- [ ] **Step 4: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/plugins/settings/StandardSettingsPlugin.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopCapabilityCard.java
git commit -m "fix(#1376): capability cards get distinct existing 32px icons, a compact header and no provides/requires line (spec 9, 11)"
```

---

### Task 9: Agents section: per-state action buttons, uninstall, installed-first sorting

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopAISettingsStorePage.java:187-252` (`agentsSection`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/AcpAgentInstallRunner.java` (add `uninstallAsync`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentRuntime.java` (add `uninstallSync` filesystem helper)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentUninstallTest.java` (new)

**Interfaces:**
- Produces:
  - `AcpAgentRuntime.uninstallSync(String registryId)`: deletes `<userDir>/ai/acp-agents/<registryId>/` recursively (all versions) and calls `invalidateConfig("acp:agent:" + registryId)`; returns true when something was deleted. Never follows symlinks out of the install root (resolve and check the prefix before deleting).
  - `AcpAgentInstallRunner.uninstallAsync(AcpAgentRuntime runtime, String registryId, String displayName, Component parent, Runnable onSuccess)`: runs `uninstallSync` on the runtime executor, shows `JIPipeDesktopDialogs.error` on failure, `onSuccess` on the EDT.
- Row contract (spec 11): every row has an action; installed rows offer "Chat" and "Uninstall"; installable-but-not-installed rows offer "Install"; rows with no usable distribution offer a disabled "Unavailable" button. Order: the debug agent first, then installed agents (name), then installable (name), then unavailable (name).

- [ ] **Step 1: Write the failing uninstall test**

`AcpAgentUninstallTest.uninstallSyncDeletesOnlyThatAgent()`: temp user dir; construct `new AcpAgentRuntime(tempUserDir, () -> tempDir)`; create `<userDir>/ai/acp-agents/agent-a/1.0/extracted/bin` with a file and `<userDir>/ai/acp-agents/agent-b/1.0/x`; call `runtime.uninstallSync("agent-a")`; assert agent-a's tree is gone, agent-b's is intact, and a second call returns false.

- [ ] **Step 2: Run tests to verify they fail**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='AcpAgentUninstallTest'`
Expected: FAIL (method missing).

- [ ] **Step 3: Implement uninstall**

`AcpAgentRuntime.uninstallSync` per Interfaces (walk the tree with `Files.walk`, sort so children delete before parents, guard the resolved path prefix). `AcpAgentInstallRunner.uninstallAsync` mirrors `installAsync`'s job shape minus the sha/extract steps.

- [ ] **Step 4: Rework the agents section**

In `agentsSection`: build rows per the row contract; the "Uninstall" action confirms with `JIPipeDesktopDialogs.confirm(parent, "Uninstall agent", "Remove the installed files of '<name>'?")` then calls `uninstallAsync`; after success re-run the section refresh (`afterInstall` runnable). The debug agent row is prepended (state READY, "Chat" action, no uninstall). Sort per the row contract.

- [ ] **Step 5: Run tests to verify they pass**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='AcpAgentUninstallTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopAISettingsStorePage.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/AcpAgentInstallRunner.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentRuntime.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentUninstallTest.java
git commit -m "feat(#1376): agents section has per-state actions (Chat, Uninstall, Install, Unavailable), installed-first order and a real uninstall (spec 11)"
```

---

### Task 10: Chat toolbar: mode and model selectors driven by the session's ACP state

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionManager.java:143-212, 282-305, 389-391` (capture modes/config options; add setters on the handle)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/JIPipeDesktopAcpChatUI.java` (selector slots)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java` (wire the handle into the chat UI on open/switch)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpSessionControlsTest.java` (new; pure extraction/apply functions)

**Interfaces:**
- Produces:
  - On `AcpSessionManager.AcpSession`: `public AcpSchema.SessionModeState getModes()`, `public List<AcpSchema.SessionConfigOption> getConfigOptions()`, `public void setMode(String modeId)` (blocking, off-EDT: `client.setSessionMode(new AcpSchema.SetSessionModeRequest(sessionId, modeId))`, then `record.setModeId(modeId)`), `public void setConfigOption(String configId, String value)` (blocking: `SetSessionConfigOptionRequest.select(...)`, then apply the response's `configOptions` to the volatile field).
  - Static pure helpers (test seam), package-private in `AcpSessionManager`: `static AcpSchema.SessionConfigOption modelOptionOf(List<AcpSchema.SessionConfigOption>)` returns the first select whose category equals `SessionConfigOptionCategory.MODEL` or null; `static List<AcpSchema.SessionConfigOption> applyConfigOptions(List<AcpSchema.SessionConfigOption> current, List<AcpSchema.SessionConfigOption> updated)` returns the updated list when non-null else the current.
  - `Outcome` (the private record) carries the response's modes and config options so `fresh`, `reinject`, and the native `loadSession` path all populate the handle.
  - `JIPipeDesktopAcpChatUI.setSessionControls(AcpSessionManager.AcpSession handle)`: (re)builds the toolbar's left side: a mode `JComboBox` when `getModes()` has at least one available mode, a model `JComboBox` when `modelOptionOf` is non-null, both disabled while `busySupplier` is true and removed when handle is null. The panel passes a `Consumer<Runnable> offEDTRunner` (enqueue on `ensureRuntime().getExecutor()` as a `JIPipeRunnable`); the selection change hands the blocking setter to it and refreshes the combo from the handle afterwards on the EDT.
- Consumes: SDK records `SessionModeState`, `SessionMode`, `SessionConfigSelect`, `SessionConfigOptionCategory.MODEL`, `SetSessionModeRequest/Response`, `SetSessionConfigOptionRequest.select/Response`.

- [ ] **Step 1: Write the failing helper tests**

`AcpSessionControlsTest`:
- `modelOptionOfFindsModelCategorySelect()`: build `SessionConfigSelect.model("model", "Model", "m1", List.of(new SessionConfigSelectOption("m1", "M1")))` plus a non-model option; assert `modelOptionOf` returns the model one; empty/null lists yield null.
- `applyConfigOptionsPrefersUpdatedNonNull()`: assert the updated list wins; a null updated list returns the current list.
- `modeStateExposesAvailableModes()` (if the capture needs a helper): a `SessionModeState` with two modes exposes both through the helper used to fill the combo.

- [ ] **Step 2: Run tests to verify they fail**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='AcpSessionControlsTest'`
Expected: FAIL.

- [ ] **Step 3: Capture and expose the session state**

Extend `Outcome` with the response's `modes` and `configOptions`; populate in `fresh` (from `NewSessionResponse`), in `reinject` (its own `newSession` call), and in the native branch (from `LoadSessionResponse`). Store both as volatile fields on the handle with the getters per Interfaces; implement `setMode`/`setConfigOption` and the two static helpers.

- [ ] **Step 4: Build the toolbar selectors and wire them**

- `JIPipeDesktopAcpChatUI`: add a left-side `JPanel` in `chatToolBar` (before the glue) hosting the two combos and a `setSessionControls(handle)` API per Interfaces; keep `addToolBarComponent` working (it inserts before the glue; the new panel lives at index 0, so insertion logic skips it).
- `JIPipeDesktopAIAssistantPanel`: in `startOpenJob`'s success path (EDT, after `activeHandle.set(handle)`) call `chatUI.setSessionControls(handle)`; in `showSessionList` and at the top of `openSession` call `chatUI.setSessionControls(null)`. The off-EDT runner is `ensureRuntime().getExecutor()` wrapped in a `JIPipeRunnable` (mirror `sendPrompt`'s job shape).

- [ ] **Step 5: Run tests to verify they pass**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='AcpSessionControlsTest,AcpSessionManagerInMemoryTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionManager.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/JIPipeDesktopAcpChatUI.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpSessionControlsTest.java
git commit -m "feat(#1376): chat toolbar switches the session mode and the agent's model via session/set_mode and session/set_config_option (spec 15)"
```

---

### Task 11: Context usage: usage updates feed a toolbar indicator instead of transcript rows

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/JIPipeDesktopAcpChatUI.java` (usage label)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/JIPipeDesktopAcpChatLogUI.java` (skip USAGE rows at render)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java:395-432, 740-754` (route usage entries to the label; initialize from history)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopContextUsageTest.java` (new; pure formatter only)

**Interfaces:**
- Produces:
  - `JIPipeDesktopChatUsage.format(Long used, Long size)`: human-readable token counts, "1.2k" style under one million, "1.2M" above; with a size "1.2k / 200k"; null or zero size renders the used value alone; null or negative used renders an empty string.
  - `JIPipeDesktopAcpChatUI.setUsage(String text)`: shows the text in a small gray toolbar label (next to the selectors), empty text hides it.
- Consumes: `AcpTranscriptEntryType.USAGE` entries (translator already maps `used`/`size` into the entry's structured fields; see `AcpSessionUpdateTranslator.java:75-83`).

- [ ] **Step 1: Write the failing formatter tests**

`JIPipeDesktopContextUsageTest`: `format(12345L, 200000L)` is `"12.3k / 200k"`; `format(1234567L, null)` is `"1.2M"`; `format(12345L, null)` is `"12.3k"` (null size shows the used value alone); `format(0L, 0L)`, `format(null, null)` and `format(-1L, 1000L)` are `""`; `format(500L, 1000L)` is `"500 / 1000"` (no decimals below 10k).

- [ ] **Step 2: Run tests to verify they fail**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='JIPipeDesktopContextUsageTest'`
Expected: FAIL.

- [ ] **Step 3: Implement formatter, label, and routing**

- Create the formatter per Interfaces (a small final utility class in `desktop/app/chat/ui`).
- `JIPipeDesktopAcpChatUI.setUsage(String)` per Interfaces.
- `JIPipeDesktopAcpChatLogUI`: rendering skips entries whose display type is USAGE (they carry no text; they would render as empty STATUS rows).
- `JIPipeDesktopAIAssistantPanel.update`: for USAGE entries of the active record call `chatUI.setUsage(JIPipeDesktopChatUsage.format(used, size))` instead of appending to the log (parse the entry's structured fields; null-safe). Change `transcriptEntries` to return the record `TranscriptLoad(List<JIPipeDesktopAcpChatLogEntry> entries, AcpTranscriptEntry lastUsage)` (private, in the panel): the last USAGE entry of the snapshot travels with the entries so `openSession` initializes the label after `setEntries`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `timeout 900 mvn test -pl jipipe-core -Dtest='JIPipeDesktopContextUsageTest,AcpSessionUpdateTranslatorTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopContextUsageTest.java
git commit -m "feat(#1376): context usage renders as a toolbar indicator instead of transcript rows (spec 15: see context)"
```

---

## Out of scope (deliberate)

- The modal stacking defect (a dialog behind a closed modal reappears, also observed during "Closing project") needs a dedicated work item: it reproduces with the new `JIPipeDesktopDialog` API too, so it is a general dialog-stack issue, not an agent-picker one.
- The MCP broker and its stdio proxy are already pure Java (spawned via `java.home` + curated classpath in `MCPBrokerClient.buildSpawnCommand` and `MCPStdioProxyMain.buildLaunchCommand`); nothing to port there.
- Registering the debug agent in the server monitor (`JIPipeServerServiceComponent`): the debug agent is a stdio subprocess following the broker/embedding-server spawn pattern, not a port server with a monitor page.
- `CurrentModeUpdate` (an agent changing its own mode) is not translated; the selectors reflect the state JIPipe last set or received at open time. Revisit if an agent in the wild uses it.
- Free-text answers to permission asks: ACP's `RequestPermissionOutcome` is an optionId or cancelled; there is no channel for custom text. The debug agent's `/choice` documents this in its `/help` output.
- Per-session model persistence across restore: the record's `modeId` is persisted (existing field); chosen config-option values are session-scoped until a real need shows up.
- OpenChamber-style context previews beyond the usage indicator.
- Further "External software" tools (uv, Git): the sheet and environment pattern is in place; each tool is its own small registration.
