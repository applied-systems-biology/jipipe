# #1416 Metadata reload, HTML contract, live session title, summary card - Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Project metadata writes from the agent layer and the settings sheet refresh the open Project overview and mark the project modified; agents learn and can use the HTMLText contract; the open AI chat header tracks the session title live; the Project overview gains a Summary box built exactly like the Description box.

**Architecture:** A new `MetadataChangedEvent` emitter on `JIPipeProjectMetadata` (mirroring `AuthorsChangedEvent`) is fired on actual change by `JIPipeAutomationAPI.setProjectMetadata` and the auto-save author merge; the workbench and the overview panel subscribe. `convertParameterValue` gains an HTMLText branch so `set_parameter` can write HTMLText parameters. The chat header re-renders when the active record's title changes. The overview's center panel gets a summary reader card cloned from the description card.

**Tech Stack:** Java 21, Swing, Maven multi-module (all changes in `jipipe-core`), JUnit 5.

**Spec:** `docs/superpowers/specs/2026-11-30-acp-metadata-reload-and-summary-design.md`

## Global Constraints

- Build/test with Java 21: prefix every mvn command with `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`.
- No em dashes or en dashes anywhere in code, Javadoc, comments, user-facing strings, or docs. Plain hyphens only.
- Owner instruction: the Summary box must use the same pattern as the Description box (same card layout, same reader setup, same `JIPipeDesktopHTMLEditor` dialog flow). Do not invent an alternative editor.
- Swing UI has no tests (project test policy): no component-structure assertions; the user verifies the running app.
- Event emitter convention (`JIPipeEventEmitter`): `subscribeLambda((emitter, event) -> ...)` for anonymous subscriptions that live as long as the emitter's owner; a named listener object + `unsubscribe(listener)` when the subscriber can be disposed (the overview panel).
- Fire metadata events only on actual change (the #753 anti-spam pattern).
- Branch: `1416-acp-metadata-reload-and-summary` (already created, design doc committed on it).

## Review Focus

- **Agent writes metadata while the overview tab is open and visible**: the Description/Summary cards, the header name/authors/license line, and the window modified marker must all update without reopening the tab. Pinned by `setProjectMetadata_firesMetadataChangedEventOnlyOnActualChange` (Task 1) + the subscription wiring (Task 3, verified by eye).
- **A no-op metadata call must not spam**: `set_project_metadata` with values identical to the stored ones fires nothing (the FAIR badge recomputation and the modified flag must not trigger). Pinned by the second half of the Task 1 test.
- **Node description write**: `set_parameter` on `jipipe:node:description` currently refuses HTMLText ("Cannot store ... HTMLText"). After Task 2 a full HTML string is stored and a plain string is wrapped; both render in the node UI. Pinned by the Task 2 tests.
- **Chat title after the first turn**: the header shows the derived title immediately after sending, then the agent's adopted title after the turn, without leaving the chat view. No automated test (Swing); verify by eye.
- **Summary box parity**: editing the summary opens the same HTML editor dialog the description uses; the card renders HTML (bold, lists) and hides when empty (tip card instead). Verify by eye.

---

### Task 1: MetadataChangedEvent, fired on actual change

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/project/JIPipeProjectMetadata.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/JIPipeAutomationAPI.java` (`setProjectMetadata`, around line 2363)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/project/JIPipeProject.java` (`addAuthorsFromGlobalList`, the emit block around line 530)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/operations/ProjectMetadataOperationsTest.java`

**Interfaces:**
- Consumes: existing `AuthorsChangedEventEmitter` pattern in `JIPipeProjectMetadata` (lines 35-61 and 203-222), existing `setProjectMetadata` body (`JIPipeAutomationAPI.java:2363-2390`).
- Produces: `JIPipeProjectMetadata.MetadataChangedEvent`, `MetadataChangedEventListener`, `MetadataChangedEventEmitter`, `getMetadataChangedEventEmitter()` - Task 3 subscribes the workbench and the overview panel to this emitter.

- [ ] **Step 1: Write the failing test**

Append to `ProjectMetadataOperationsTest` (imports to add: `org.hkijena.jipipe.api.project.JIPipeProjectMetadata`, `java.util.ArrayList`, `java.util.List`):

```java
@Test
void setProjectMetadata_firesMetadataChangedEventOnlyOnActualChange() {
    JIPipeProject project = new JIPipeProject();
    project.getMetadata().setName("Original");
    List<JIPipeProjectMetadata.MetadataChangedEvent> events = new ArrayList<>();
    project.getMetadata().getMetadataChangedEventEmitter()
            .subscribeLambda((emitter, event) -> events.add(event));

    // A value that differs from the stored one fires exactly one event
    setMetadata(project, mapper.createObjectNode().put("name", "Renamed"));
    assertEquals(1, events.size());

    // Re-writing the same value changes nothing and fires nothing
    setMetadata(project, mapper.createObjectNode().put("name", "Renamed"));
    assertEquals(1, events.size());
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn test -pl jipipe-core -q -o -Dtest=ProjectMetadataOperationsTest`
Expected: COMPILATION ERROR (no `getMetadataChangedEventEmitter`).

- [ ] **Step 3: Add the event trio to `JIPipeProjectMetadata`**

Mirror the `AuthorsChangedEvent` trio exactly (same file, same style: non-serialized runtime emitter field next to `authorsChangedEventEmitter` at line 47, getter next to line 59, event/listener/emitter classes next to lines 203-222). Event class Javadoc: "A change to any field of the project metadata (feature #1416). Fired only on an actual change by write paths that bypass the parameter commit, so UI displaying the metadata can refresh."

- [ ] **Step 4: Track actual changes and fire once in `setProjectMetadata`**

Rewrite the field-application block of `JIPipeAutomationAPI.setProjectMetadata` (lines 2370-2389) so each provided value is only applied when it differs from the stored one (strings via `Objects.equals`; `HTMLText` fields via `new HTMLText(value).equals(current)` - `HTMLText.equals` compares the html string; authors/acknowledgements keep the existing `JsonUtils.toJsonString` comparison). Collect a `changed` flag; at the end:

```java
if (changed) {
    project.getMetadata().getMetadataChangedEventEmitter()
            .emit(new JIPipeProjectMetadata.MetadataChangedEvent(project.getMetadata()));
}
```

The authors branch keeps its existing `AuthorsChangedEvent` emit - an authors change may fire both events. Update the method Javadoc: fires `MetadataChangedEvent` when anything changed.

- [ ] **Step 5: Fire from the auto-save author merge**

In `JIPipeProject.addAuthorsFromGlobalList` (lines 530-532), inside the existing `if (!authorsBefore.equals(...))` block, add below the `AuthorsChangedEvent` emit:

```java
metadata.getMetadataChangedEventEmitter().emit(new JIPipeProjectMetadata.MetadataChangedEvent(metadata));
```

- [ ] **Step 6: Run the test to verify it passes**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn test -pl jipipe-core -q -o -Dtest=ProjectMetadataOperationsTest`
Expected: PASS (all tests of the class, including the new one).

- [ ] **Step 7: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/project/JIPipeProjectMetadata.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/project/JIPipeProject.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/JIPipeAutomationAPI.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/operations/ProjectMetadataOperationsTest.java
git commit -m "feat(#1416): metadata-changed event on the automation and auto-save write paths"
```

---

### Task 2: HTMLText branch in convertParameterValue

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/JIPipeAutomationAPI.java` (`convertParameterValue`, lines 3009-3074)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/AutomationUtilityHelpersTest.java`

**Interfaces:**
- Consumes: `HTMLText` (already imported in `JIPipeAutomationAPI`, line 68); the test file already imports `JIPipeAutomationAPI` and `HTMLText` is to be imported (`org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText`).
- Produces: `convertParameterValue(String, Class)` now accepts `HTMLText.class` - Task 6 documents this in the `set_parameter` schema text.

- [ ] **Step 1: Write the failing tests**

Append to `AutomationUtilityHelpersTest`:

```java
@Test
void htmlTextParameterTakesFormattedHtml() {
    String html = "<html><head></head><body><p>A <b>bold</b> summary</p></body></html>";
    HTMLText converted = (HTMLText) JIPipeAutomationAPI.convertParameterValue(html, HTMLText.class);
    assertEquals(html, converted.getHtml());
}

@Test
void htmlTextParameterWrapsPlainText() {
    HTMLText converted = (HTMLText) JIPipeAutomationAPI.convertParameterValue("A <b>bold</b> summary", HTMLText.class);
    assertEquals("<html><head></head><body>A <b>bold</b> summary</body></html>", converted.getHtml());
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn test -pl jipipe-core -q -o -Dtest=AutomationUtilityHelpersTest`
Expected: FAIL - the current converter throws `IllegalArgumentException: Cannot store ... HTMLText`.

- [ ] **Step 3: Add the branch**

In `convertParameterValue`, directly after the `String.class` branch (line 3011):

```java
if (fieldClass == HTMLText.class) {
    // Full HTML passes through; plain text is wrapped into a complete
    // document (the same behavior as every other HTMLText write path)
    return new HTMLText(value);
}
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn test -pl jipipe-core -q -o -Dtest=AutomationUtilityHelpersTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/JIPipeAutomationAPI.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/AutomationUtilityHelpersTest.java
git commit -m "feat(#1416): set_parameter accepts HTMLText parameters (full HTML or wrapped plain text)"
```

---

### Task 3: UI reload subscriptions (workbench + overview)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/JIPipeDesktopProjectWorkbench.java` (next to the authors subscription, line 343)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/JIPipeDesktopProjectOverviewUI.java` (constructor after line 148's run-set subscription; `dispose()` at lines 156-168)

**Interfaces:**
- Consumes: `getMetadataChangedEventEmitter()` (Task 1), `getParameterChangedEventEmitter()` (inherited from `AbstractJIPipeParameterCollection`, fires when the project settings sheet commits metadata through reflection parameter access).

- [ ] **Step 1: Workbench subscription**

Directly below line 343's authors subscription add:

```java
project.getMetadata().getMetadataChangedEventEmitter().subscribeLambda((emitter, event) ->
        SwingUtilities.invokeLater(() -> setProjectModified(true)));
```

- [ ] **Step 2: Overview subscriptions with proper unsubscribe**

The overview panel can be disposed, so use a named listener object (no `unsubscribeLambda` exists on `JIPipeEventEmitter`). Add a field and inner class, subscribe in the constructor (after line 126's `RunSetsModifiedEventListener` subscription), and unsubscribe in `dispose()` alongside the existing run-set executor unsubscriptions (lines 166-167):

```java
private final ProjectMetadataReloadListener metadataReloadListener = new ProjectMetadataReloadListener();

private class ProjectMetadataReloadListener implements JIPipeProjectMetadata.MetadataChangedEventListener,
        JIPipeParameterCollection.ParameterChangedEventListener {
    @Override
    public void onMetadataChanged(JIPipeProjectMetadata.MetadataChangedEvent event) {
        SwingUtilities.invokeLater(JIPipeDesktopProjectOverviewUI.this::refreshAll);
    }

    @Override
    public void onParameterChanged(JIPipeParameterCollection.ParameterChangedEvent event) {
        SwingUtilities.invokeLater(JIPipeDesktopProjectOverviewUI.this::refreshAll);
    }
}
```

Constructor: `getProject().getMetadata().getMetadataChangedEventEmitter().subscribe(metadataReloadListener);` and `getProject().getMetadata().getParameterChangedEventEmitter().subscribe(metadataReloadListener);`
`dispose()`: `unsubscribe(metadataReloadListener)` on both emitters. Add the imports `org.hkijena.jipipe.api.parameters.JIPipeParameterCollection` and `org.hkijena.jipipe.api.project.JIPipeProjectMetadata`.

- [ ] **Step 3: Compile**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn compile -pl jipipe-core -q`
Expected: BUILD SUCCESS (no output with -q).

- [ ] **Step 4: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/JIPipeDesktopProjectWorkbench.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/JIPipeDesktopProjectOverviewUI.java
git commit -m "feat(#1416): overview and workbench react to project metadata changes"
```

---

### Task 4: Summary card on the Project overview (description box pattern)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/JIPipeDesktopProjectOverviewUI.java`

**Interfaces:**
- Consumes: the existing description card machinery: field `descriptionReader` (line 98), its initialization (lines 128-133), the description block in `refreshCenterPanel` (lines 268-274), `editProjectDescription` (lines 297-309), `addPanelToCenterPanel`, `addToTipsPanel`.

- [ ] **Step 1: Clone the reader**

Add field `private final JTextPane summaryReader;` next to `descriptionReader`, and initialize it in the constructor exactly like `descriptionReader` (content type `text/html`, `JIPipeDesktopHTMLEditorKit`, not editable, `UIUtils.registerHyperlinkHandler`).

- [ ] **Step 2: Summary block in `refreshCenterPanel`, above the description block**

Insert before the description `if` (line 268), same structure:

```java
if (!StringUtils.isNullOrEmpty(getProject().getMetadata().getSummary().toPlainText())) {
    addPanelToCenterPanel(JIPipe.RESOURCES.getIcon32("actions/document-properties.png"), "Summary", summaryReader,
            UIUtils.makeButtonTransparent(UIUtils.createButton("", JIPipe.RESOURCES.getIcon16("actions/edit.png"), this::editProjectSummary)));
    summaryReader.setText(getProject().getMetadata().getSummary().getHtml());
} else {
    addToTipsPanel(tipsGrid, "Write a summary", "Write a short summary of what the workflow does. A summary is required for the FAIR check.",
            UIUtils.makeButtonTransparent(UIUtils.createButton("Edit metadata", JIPipe.RESOURCES.getIcon16("actions/edit.png"), this::editProjectSummary)));
}
```

- [ ] **Step 3: `editProjectSummary` mirrors `editProjectDescription`**

```java
private void editProjectSummary() {
    JIPipeDesktopHTMLEditor editor = new JIPipeDesktopHTMLEditor(getDesktopProjectWorkbench(), JIPipeDesktopHTMLEditor.Mode.Full, JIPipeDesktopHTMLEditor.WITH_SCROLL_BAR);
    editor.setText(getProject().getMetadata().getSummary().getHtml());
    Optional<Button> result = JIPipeDesktopDialogs.builder(this, "Edit project summary")
            .content(editor)
            .buttons(Button.OK, Button.CANCEL)
            .size(800, 600)
            .show();
    if (result.orElse(null) == Button.OK) {
        getProject().getMetadata().setSummary(new HTMLText(editor.getHTML()));
        refreshCenterPanel();
    }
}
```

- [ ] **Step 4: Compile**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn compile -pl jipipe-core -q`
Expected: BUILD SUCCESS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/JIPipeDesktopProjectOverviewUI.java
git commit -m "feat(#1416): summary card on the project overview (same pattern as the description card)"
```

---

### Task 5: Live chat session title

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java`

**Interfaces:**
- Consumes: `updateActiveTitle(AcpSessionRecord, AcpRestoreResult)` (line 1878), `onAcpMetadataChange(String)` (line 679), the first-prompt title derivation in `sendPrompt` (lines 970-980), the local `handle` variable in both methods.

- [ ] **Step 1: Track the last shown title**

Add an EDT-only field `private String lastShownTitle;`. At the end of `updateActiveTitle`, set `lastShownTitle = record.getTitle();`.

- [ ] **Step 2: Re-render on metadata change**

In `onAcpMetadataChange`, inside the `invokeLater`, after the existing `setSessionControls` block:

```java
if (!java.util.Objects.equals(record.getTitle(), lastShownTitle)) {
    updateActiveTitle(record, handle == null ? null : handle.getRestoreResult());
}
```

(`handle` is the method's existing local `activeHandle.get()`.)

- [ ] **Step 3: Re-render right after the first-prompt title derivation**

In `sendPrompt`, inside the `if (derived != null)` block (lines 974-979), after `sessionListPanel.refresh();`:

```java
updateActiveTitle(activeRecord, handle.getRestoreResult());
```

- [ ] **Step 4: Compile**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn compile -pl jipipe-core -q`
Expected: BUILD SUCCESS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java
git commit -m "feat(#1416): chat header tracks the active session title live"
```

---

### Task 6: Agent-facing HTML contract texts

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/ModificationOperations.java` (`SetProjectMetadata` SPEC lines 515-524 + `getDescription` line 538; `SetParameter` SPEC `value` entry line 452)
- Modify: `jipipe-core/src/main/resources/org/hkijena/jipipe/api/acp/context/agents-block.md` (Rules section)
- Modify: `jipipe-core/src/main/resources/org/hkijena/jipipe/api/acp/context/skills/jipipe-pipelines/SKILL.md` (the `set_parameter` sentence, line 13)

**Interfaces:**
- Consumes: Task 2's conversion behavior (the texts describe what the code now does).

- [ ] **Step 1: Schema texts**

`SetProjectMetadata` SPEC, replace the `description` and `summary` entries:

```java
.string("description", "New project description as formatted HTML (for example '<p>...</p>' with tags like <b>, <i>, <ul>/<li>, <a href); plain text is accepted and rendered literally. The current description is kept when omitted")
.string("summary", "New short summary as formatted HTML (for example '<p>...</p>'); plain text is accepted and rendered literally. The current summary is kept when omitted; a blank string is stored as-is (clears the field)")
```

`SetProjectMetadata.getDescription()`: insert "Description and summary are formatted HTML (plain text is rendered literally). " before "The FAIR check needs".

`SetParameter` SPEC, append to the `value` description: ". HTML text parameters (for example the node description 'jipipe:node:description') take formatted HTML; plain text is accepted and rendered literally"

- [ ] **Step 2: agents-block.md rule**

In the Rules section, after the layout convention line (line 24), add:

```markdown
- HTML text fields (the project description and summary set with set_project_metadata, and the node description parameter `jipipe:node:description`) are formatted HTML: write `<p>...</p>` with tags like `<b>`, `<i>`, `<ul>`/`<li>`, `<a href="...">`. Plain text is accepted and rendered literally (line breaks do not become line breaks).
```

- [ ] **Step 3: jipipe-pipelines skill**

Extend the `set_parameter` parenthetical in line 13 with: `. HTML text parameters (for example the node description) take formatted HTML; plain text renders literally`

- [ ] **Step 4: Compile and run the schema tests**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn test -pl jipipe-core -q -o -Dtest='AutomationOperationsSchemaTest,AutomationSchemaBijectionTest,AutomationOperationRegistryDefaultsTest'`
Expected: PASS (no test pins the changed description strings; this proves it).

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/ModificationOperations.java \
        jipipe-core/src/main/resources/org/hkijena/jipipe/api/acp/context/agents-block.md \
        jipipe-core/src/main/resources/org/hkijena/jipipe/api/acp/context/skills/jipipe-pipelines/SKILL.md
git commit -m "docs(#1416): HTML contract for HTMLText fields in schemas, agents block, and skill"
```

---

### Task 7: Full verification and push

- [ ] **Step 1: Clean compile of the whole reactor**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn clean compile -q`
Expected: BUILD SUCCESS.

- [ ] **Step 2: Full jipipe-core test suite**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn test -pl jipipe-core -q -o`
Expected: BUILD SUCCESS, 0 failures (the suite was green at 1841+ tests before this branch).

- [ ] **Step 3: Push**

Run: `git push -u origin 1416-acp-metadata-reload-and-summary`

- [ ] **Step 4: Report on the work item**

Post a note on https://asb-git.hki-jena.de/RGerst/jipipe/-/work_items/1416 summarizing the four fixes, the branch name, and what the user should verify by eye (overview reload on agent metadata write, modified marker, summary card, chat title, node description via set_parameter). Do not close the work item.
