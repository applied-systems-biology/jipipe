# Milestone 28 (AI features roundup 2026-12) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans (native, in-session) to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Resolve the three work items of milestone 28: #1490 (setup does not start MCP), #1491 (statusbar menu cleanup), #1492 (AI monitor rework).

**Architecture:** #1490 fixes a missed event-driven start by writing the MCP enable setting through the parameter access. #1491 slims the AI statusbar popup to three entries. #1492 reorganizes the AI monitor into Overview / MCP / ACP / Embedding / Logs and introduces one unified file-backed AI progress log that embedding operations, MCP dispatches, and broker entries all write into.

**Tech Stack:** Java 21, Swing, Maven multi-module (changes are all inside `jipipe-core`).

**Spec:** GitLab work items #1490, #1491, #1492 (milestone "AI features roundup 2026-12"), https://asb-git.hki-jena.de/RGerst/jipipe/-/milestones/28

## Global Constraints

- Branch naming `<issue-id>-<name-in-kebab-case>`, cut from `master`, worked in the primary checkout (no worktrees).
- Every MR: milestone "AI features roundup 2026-12" + exactly one `semver::*` label (#1490, #1491: `semver::nobump`; #1492: `semver::minor`).
- No em dashes or en dashes in code, comments, or strings.
- No Swing UI structure tests; the user verifies the UI by eye. No tests for trivial changes.
- Never bump POM versions manually.
- Icons: do NOT create icons; use existing resources (#1492 tabs: MCP `actions/ai-mcp.png`, ACP `actions/ai-chat.png`, Embedding `actions/ai-embedding.png`).
- Verification command: `mvn -q -pl jipipe-core compile` (plus targeted existing tests where they apply).

---

### Task A: #1490 - "Setup & enable MCP" must start MCP

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopCapabilityInstallDialog.java` (`afterInstallSteps`)

**Root cause (investigated):** `afterInstallSteps` writes `MCPApplicationSettings.getInstance().setEnable(true)` - a direct setter that fires no parameter change event. The live start of the MCP layer is driven solely by the GUI launcher's subscriber to the sheet's parameter change events for key `enable` (`GuiCommand.WindowWatcher` -> `onEnableSettingChanged` -> `startMcpFromHooks`). The AI monitor's own confirm flow documents and uses the correct path: `settings.setParameter("enable", true)`.

- [x] Replace the direct setter write in `afterInstallSteps` with `setParameter("enable", true)` (keep the `saveLater()`); update the comment: the write goes through the parameter access so the change event starts the layer through the lifecycle owner, exactly the settings-checkbox path; the terms check right before already persisted acceptance, so the subscriber's `ensureAccepted` is a no-op.
- [x] `mvn -q -pl jipipe-core compile` passes.
- [x] Commit, push branch `1490-ai-setup-start-mcp`, open MR (semver::nobump, milestone, `Closes #1490`). -> **!325**

### Task B: #1491 - AI statusbar menu cleanup

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/statusbar/JIPipeDesktopAIManager.java`

- [x] `rebuildOptionsMenu()`: remove the embedding model entries (Load/Unload, Show error details) and the now-redundant leading separator. Menu contents: `AI monitor`, separator, `Configure AI features ...` (opens the AI store section), `Configure AI permissions ...` (opens the MCP section).
- [x] Delete the now-unused private methods (`startEmbeddingModel`, `stopEmbeddingModel`, `showErrorDetails`, the aliasing `openAISettingsSection`); keep the microservice-state listener (it repaints the status graph).
- [x] Update the class javadoc (the popup no longer merges embedding entries).
- [x] `mvn -q -pl jipipe-core compile` passes.
- [x] Commit, push branch `1491-ai-statusbar-menu-cleanup`, open MR (semver::nobump, milestone, `Closes #1491`). -> **!326**

### Task C: #1492 - AI monitor rework (implemented for review; merge only after the user's go)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/service/components/JIPipeAIServiceComponent.java` (unified log store)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/automation/JIPipeDesktopMCPIntegration.java` (dispatch entries into the unified log)
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/automation/McpAttachInstructions.java` (shared "copy instructions for agent" system)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopCapabilityCard.java` (use the shared system)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/monitor/JIPipeDesktopAIMonitorWindow.java` (five tabs in order)
- Modify: `JIPipeDesktopAIMonitorOverviewPage.java` (graph + link to the AI setup page only)
- Modify: `JIPipeDesktopAIMonitorMCPPage.java` (ai-mcp icon, client configuration via the shared system, ACP section removed)
- Create: `JIPipeDesktopAIMonitorAcpPage.java` (connections + sessions, moved from the MCP page)
- Create: `JIPipeDesktopAIMonitorEmbeddingPage.java` (embedding model management, moved from the Overview page)
- Create: `JIPipeDesktopAIMonitorLogsPage.java` (unified log page)
- Delete: `JIPipeDesktopAIMonitorLogPage.java`, `JIPipeDesktopAIMonitorEmbeddingLogPage.java`, `JIPipeDesktopAIMonitorMCPOperationsPage.java`, `JIPipeDesktopAIMonitorBrokerLogPage.java`

**Design decisions:**

- **Unified log (one interface, one log):** `JIPipeAIServiceComponent` owns ONE file-backed store `aiLog` = `JIPipeProgressLog.create(<global logs base>/<uuid>.ndjson, uuid, "AI")`; `embeddingProgressInfo` becomes a root handle over it, so every existing embedding log write lands in the unified store with no mirroring. `getAiLog()` exposes it.
- **MCP dispatches:** `JIPipeDesktopMCPIntegration.onCall` (already the single point where the operation ring is fed, has outcome + duration) writes one child node per dispatch into the AI log: label `MCP: <operationId>`, one line `project | outcome | duration`, node finished COMPLETED/FAILED, ERROR level on failure. Guarded, never breaks dispatch.
- **Broker entries:** the Logs page fetches broker logs (the old broker log page's SwingWorker + in-flight guard) and forwards unseen entries (timestamp newer than the last forwarded one; dedupe state lives in the service) into a lazily created `MCP broker` node via `forwardBrokerLogEntries(List<ServerLogEntry>)`.
- **Client configuration "same system as the AI setup page":** extract the capability card's attach-prompt building (discovery-file endpoint URL, token helpers, `AcpMcpPromptGenerator.combined`, copy + preview dialog) into `McpAttachInstructions`; the card and the MCP page both use it. The MCP page's Client configuration section replaces the raw JSON "Copy MCP settings" with "Copy instructions for agent" (enabled while a broker URL is available).
- **Tabs in order:** Overview (`document-preview.png`), MCP (`ai-mcp.png`), ACP (`ai-chat.png`), Embedding (`ai-embedding.png`), Logs (`history.png`). The MCP page's Status group header switches from `robot.png` to `ai-mcp.png`.
- **Overview:** only the activity graph (with legend + ACP supplier) and one wide "Open AI setup" action opening `JIPipeDesktopAIStoreApplicationSettings.ID`.
- **ACP page:** form panel with `Connections` and `Sessions` group headers; the rows move verbatim from the MCP page's `rebuildAcp()`; refresh on the window timer.
- **Embedding page:** the former Overview `ModelSection` (status, model type, model ID, last error, start/stop with the setup-page fallback).
- **Logs page:** `JIPipeDesktopProgressTreePanel` over `getAiLog()` + store batch subscription (closed in `dispose()`); broker fetch on refresh and on MCP status events.

- [x] Implement the unified store change; `mvn -q -pl jipipe-core compile`
- [x] Implement MCP dispatch entries; compile
- [x] Extract `McpAttachInstructions`; rewire the card; compile
- [x] Rework the window tabs; rewrite Overview; rework MCP page; compile
- [x] Create ACP, Embedding, Logs pages; delete the four old pages; compile
- [x] Run `mvn -pl jipipe-core test -Dtest='JIPipeDesktopMCPCallEventTest,JIPipeDesktopCapabilityInstallDialogTest,AcpMcpPromptGeneratorTest'` (11 tests, 0 failures)
- [x] Commit, push branch `1492-ai-monitor-rework`, open DRAFT MR (semver::minor, milestone, `Closes #1492`); merge only after the user's review -> **!327 (Draft)**

### Task D: Monitoring

- [x] Watch MRs !325, !326, !327: automation `aut_26d4d261b001VlysoGlFbdLnPf` checks pipeline status, merge state, conflicts, and new comments every 10 minutes, stays quiet while nothing changes, reports failures (for fixing), merges, and comments.
- [ ] Deferred minors: none open.
