# AI Assistant Panel Hamburger Menu Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Consolidate the AI assistant panel's header and prompt-row actions into one header hamburger menu, and explain the provisioned context files on fresh sessions.

**Architecture:** `JIPipeDesktopAcpChatUI` (prompt row) loses its export-transcript button and its transfer button; the panel (`JIPipeDesktopAIAssistantPanel`) owns one header hamburger that dispatches to the existing flows. The panel exposes the export save logic its chat UI already holds, gains a rename action, and renders a second UI-only notice on fresh sessions naming the launched agent's provisioned files (via `AcpAgentConventions` and `AcpAgentContextProvisioner.SKILL_IDS`).

**Tech Stack:** Java 21, Swing, Maven, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-11-26-ai-panel-hamburger-menu-design.md`

## Global Constraints

- No Swing interaction tests. Swing structure is verified by eye by the user (project ruling 2026-10-20); headless tests only, and only for non-trivial logic (string composition, guards). Never initialize the JIPipe node registry in tests.
- No em dashes (U+2014) or en dashes (U+2013) anywhere: code, comments, tooltips, menu texts, notice texts.
- Stable string literals; never code-derived ids.
- Commits: `type(#1376): subject`, lowercase imperative, explicit `git add`.
- Attention is Edit with the stuck point: interrupted sessions must skip the notice (no false claim).
- Removing the buttons must not remove the flows: export keeps JSON and Markdown with the same save dialog; transfer keeps the picker flow; settings keeps its deep link.
- `mvn -q compile -pl jipipe-core` before claiming any Java step done.
- Branch: `1376-acp-client-and-ai-panel` (joins MR !220). Do not push.

## Review Focus

1. **Interrupted sessions** (the open failed before any prompt): the session manager appends the error to the transcript as a NOTICE entry, so "transcript is empty" already skips the notice - no false "files were created" claim. Pinned by a test: a record holding one NOTICE entry must not show the notice.
2. **The session-list card**: the hamburger's session actions are grayed there and never throw (no active record). Panels without a session still open the menu.
3. **Rename with blank or unchanged input**: keeps the existing title, never clears it, never marks the project modified for nothing.
4. **Unknown or unresolvable launch config**: the notice uses the generic wording (no crash, no null agent name).
5. **Export from the menu on the list card**: disabled, not a no-op dialog with a null record.

---

### Task 1: Export and transfer leave the prompt row; the panel exports

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/JIPipeDesktopAcpChatUI.java` (fields ~98-104, creation ~171-174, listener wiring ~263-270, toolbar assembly ~276-280, `setHandOverCallback`/`setAgentName` Javadoc, `showExportMenu` ~413-427, `exportTranscript` ~439)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java` (`import` block, `initialize()` ~211 `setHandOverCallback` call)

**Interfaces:**
- Consumes: existing `AcpTranscriptExport.toJson`, `toUserMarkdown`, `suggestFileName`; `handOverCallback`/`agentButton` today.
- Produces: package-level `enum AcpTranscriptExportFormat { JSON, MARKDOWN }` in the assistant package with `String extension()` (`.json`, `.md`) and `boolean asJson()`; `public void exportTranscript(AcpTranscriptExportFormat format)` on `JIPipeDesktopAIAssistantPanel` - exports the active record; disabled when none. `public void openHandOverPicker()` becomes public (menu entry). `JIPipeDesktopAcpChatUI` no longer has an export button, `showExportMenu()`, or `exportTranscript(record, boolean)`; its `handOverCallback` setter and `agentButton` are removed.

- [ ] **Step 1: Write the failing test**

```java
// JIPipeDesktopAIAssistantPanelTest (headless, no Swing)
@Test
void exportFormatPicksTheRightExtension() {
    assertEquals(".json", AcpTranscriptExportFormat.JSON.extension());
    assertEquals(".md", AcpTranscriptExportFormat.MARKDOWN.extension());
}
```

Only this atomic guarantee gets a test; the Swing move itself is verified by eye.

- [ ] **Step 2: Run it, confirm failure** (`AcpTranscriptExportFormat` missing).

- [ ] **Step 3: Implement**

Create `enum AcpTranscriptExportFormat { JSON, MARKDOWN }` with `String extension()` (`.json`, `.md`) and `boolean asJson()`. Move the body of `JIPipeDesktopAcpChatUI.exportTranscript(record, asJson)` into `JIPipeDesktopAIAssistantPanel.exportTranscript(AcpTranscriptExportFormat)` operating on `activeRecord` (no record: return silently, the menu item is disabled anyway). Delete `exportButton` and its creation and toolbar insertion, `showExportMenu()`, the old export method, `agentButton` and its wiring, and `handOverCallback` plus `setHandOverCallback` and the chat UI's `setAgentName` use of `agentButton` (keep `setAgentName` if the label is still shown elsewhere; otherwise delete it and its call site). Remove the panel's `chatUI.setHandOverCallback(this::openHandOverPicker)`.

- [ ] **Step 4: Run it green** plus `mvn -q compile -pl jipipe-core`.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/JIPipeDesktopAcpChatUI.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/AcpTranscriptExportFormat.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/ai/assistant/AcpTranscriptExportFormatTest.java
git commit -m "refactor(#1376): move export and transfer out of the prompt row"
```

---

### Task 2: The header hamburger replaces the gear and the New button

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java` (header block ~950-988, fields ~129-130, `showCard`/`showSessionList`/`openSession` refresh points)

**Interfaces:**
- Consumes: `AcpTranscriptExportFormat.extension()/asJson()` and `exportTranscript(format)` (Task 1); `openHandOverPicker()` (Task 1, now public); `reloadNewSessionMenu(JPopupMenu)`; the settings deep link; `startNewSessionWithPicker()`.
- Produces: `private JButton headerMenuButton` (field, not `final`: built in `initialize()`); `private void reloadHeaderMenu(JPopupMenu menu)`; `private void openSessionFolder()`; `private void renameActiveSession()`.

- [ ] **Step 1: No new test.** Swing structure is verified by eye. The only logic added here is the record guard, covered by Review Focus 5's disabled-item check at review time.

- [ ] **Step 2: Implement**

`headerActions` holds only `headerMenuButton`: `UIUtils.createIconOnlyButton("More actions", JIPipe.RESOURCES.getIcon16("actions/hamburger-menu.png"), null)` with `UIUtils.addReloadablePopupMenuToButton(headerMenuButton, new JPopupMenu(), this::reloadHeaderMenu)`. `reloadHeaderMenu` builds:

1. `JMenuItem newSession = new JMenuItem("New session", actions/document-new.png)` whose popup is filled by `reloadNewSessionMenu` (a submenu `JMenu`, so the existing loader's `JPopupMenu` signature is adapted with a one-line delegate or the loader retyped to `javax.swing.JPopupMenu` and the submenu's `PopupMenu` filled from it).
2. `JMenuItem("Open AI settings", actions/configure.png)` running the gear's exact `openSettingsSection` call.
3. `menu.addSeparator()`.
4. `JMenuItem("Transfer to another agent")`, `JMenuItem("Export session transcript")` with a submenu holding "Export as JSON" and "Export as Markdown" (each calls `exportTranscript(AcpTranscriptExportFormat.X)`), `JMenuItem("Open session folder")`, `JMenuItem("Rename session")`.
5. Items 4 are `setEnabled(activeRecord != null)`; open-folder additionally requires a non-blank cwd.

`openSessionFolder()` calls `UIUtils.desktopOpenFile(Path.of(activeRecord.getCwd()))`. `renameActiveSession()` asks for the title seeded with `activeRecord.getTitle()` (existing dialog pattern of the panel), and on a non-blank changed value: `setTitle`, `getDesktopProjectWorkbench().setProjectModified(true)`, `sessionListPanel.refresh()`, and refresh the header title (reuse the chat-card title refresh path that sets `headerTitle`).

- [ ] **Step 3: Verify by eye in a running instance** (the user's check; the implementer confirms compile and that both cards open the menu).

- [ ] **Step 4: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java
git commit -m "feat(#1376): one header menu for session actions"
```

---

### Task 3: Fresh sessions explain the provisioned context files

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java` (the fresh-session guidance block ~422-430)
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/AcpContextFilesNotice.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/ai/assistant/AcpContextFilesNoticeTest.java`

**Interfaces:**
- Consumes: `AcpAgentConventions.forLaunchConfig(AcpLaunchConfig)` and its `instructionFile()`/`skillRoot()`; `AcpAgentContextProvisioner.SKILL_IDS.size()`.
- Produces: `static String AcpContextFilesNotice.text(AcpAgentConventions conventions, int skillCount)` and `static boolean AcpContextFilesNotice.shouldShow(AcpSessionRecord record)`.

- [ ] **Step 1: Write the failing tests**

```java
@Test
void textNamesTheAgentsOwnFiles() {
    String t = AcpContextFilesNotice.text(AcpAgentConventions.OPENCODE, 7);
    assertTrue(t.contains("AGENTS.md"));
    assertTrue(t.contains(".opencode/skills"));
    assertTrue(t.contains("seven") || t.contains("7"));
    assertFalse(t.contains("CLAUDE.md"));
}

@Test
void textForTheGenericFallbackNamesTheInteropRoot() {
    assertTrue(AcpContextFilesNotice.text(AcpAgentConventions.GENERIC, 7).contains(".agents/skills"));
}

@Test
void freshRecordShowsTheNotice() {
    AcpSessionRecord r = AcpSessionRecord.create("s", "New session", "acp:agent:opencode", "/tmp/x");
    assertTrue(AcpContextFilesNotice.shouldShow(r));
}

@Test
void recordWithAnErrorNoticeSkipsTheNotice() {
    // A failed open leaves the session manager's error NOTICE in the
    // transcript: the session never started, so no "files were created".
    AcpSessionRecord r = AcpSessionRecord.create("s", "New session", "acp:agent:opencode", "/tmp/x");
    r.getTranscript().add(new AcpTranscriptEntry("id", "mid", AcpTranscriptEntryType.NOTICE,
            "Opening the AI session failed: boom", null, null, null, null, null, null, null, null));
    assertFalse(AcpContextFilesNotice.shouldShow(r));
}
```

`shouldShow` is exactly the existing guidance condition: the record's transcript is null or empty (the same check the "You can now type..." entry uses). A persisted NOTICE (an agent notice or an error from a failed open) means the session has content, so the notice does not show.

- [ ] **Step 2: Run, confirm failure.**

- [ ] **Step 3: Implement** `AcpContextFilesNotice` (text composition + `shouldShow`) and wire it: in the fresh-session block, after the existing guidance notice, `if (AcpContextFilesNotice.shouldShow(record)) chatUI.appendUiEntry(NOTICE, AcpContextFilesNotice.text(AcpAgentConventions.forLaunchConfig(resolveConfigFor(record)), AcpAgentContextProvisioner.SKILL_IDS.size()))`. Add the private helper `private AcpLaunchConfig resolveConfigFor(AcpSessionRecord record)` returning `ensureRuntime().resolveConfig(record.getLaunchConfigId())` wrapped so a blank id or a runtime failure returns null (`forLaunchConfig(null)` is GENERIC, so the panel never needs its own null branch). Do not reuse `agentNameOf`: it reads the cached registry, not the launch config.

- [ ] **Step 4: Run the class green**, then the full `jipipe-core` suite once.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/AcpContextFilesNotice.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/ai/assistant/AcpContextFilesNoticeTest.java
git commit -m "feat(#1376): fresh sessions explain the provisioned context files"
```

---

## Verification (after all tasks)

- Full `mvn -q clean test -pl jipipe-core` (previous green baseline was 2067 run, 0 failures, 2 known env-conditional skips; expect that plus the new tests) and `mvn test -pl jipipe-launcher -am` (173, 0 failures); revert the launcher's regenerated side-effect files before committing anything.
- Eye check: header shows back arrow, title, meta, hamburger only; the menu has all six entries, the four session actions grayed on the session list; transfer opens the picker; export writes JSON and Markdown; open session folder opens the session cwd; rename updates header and list; a fresh opencode session shows the guidance notice and the context-files notice naming `AGENTS.md` and `.opencode/skills/`; a restored session shows neither; the prompt row has no export or transfer button.