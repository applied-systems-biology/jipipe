# #1416: metadata reload, HTML contract, live session title, summary card

Date: 2026-11-30
Work item: https://asb-git.hki-jena.de/RGerst/jipipe/-/work_items/1416
Branch: `1416-acp-metadata-reload-and-summary`

## Intent

In a test run an ACP agent was asked to provide name, description, and summary for the open project.
The write succeeded, but the result was broken for the user in three ways, and one gap was named:

1. The "Project overview" page did not update after the agent wrote the metadata.
2. The agent was not aware that HTMLText fields (project description and summary, node descriptions)
   are formatted HTML.
3. The open agent session still showed the title "OpenCode [new session]"; the session list behind it
   showed the correct (agent-chosen) title.
4. Gap: the Project overview should show a "Summary" box above the Description box, so the summary can
   be reviewed and edited without opening the project metadata.

## Goals

- **G1 Reload**: UI surfaces that display project metadata update when the metadata changes from
  outside their own edit dialogs: the agent path (`set_project_metadata`) and the project settings
  sheet path (reflection parameter commit). The project window is marked modified, like graph writes
  already are.
- **G2 HTML contract**: an agent can write HTMLText parameters, and every agent-facing text states the
  rule: HTMLText fields take formatted HTML; plain text is accepted and wrapped (the `new HTMLText(...)`
  behavior every other write path already uses).
- **G3 Live session title**: when the active session record's title changes (first-prompt derivation,
  agent-side adoption after the turn), the open chat header updates immediately.
- **G4 Summary card**: a Summary box on the Project overview above the Description box.

## Non-goals

- No new event fan-out beyond project metadata (node-level metadata, compartment names are separate
  mechanisms).
- No change to the read side of `projectMetadata` (it keeps returning plain text via `toPlainText()`;
  the write contract is documented instead).
- No changes to HTMLText serialization.
- No Swing interaction tests (project test policy: the user verifies the UI by eye).

## Constraints

- Owner instruction: **do not reinvent the summary box - use the same pattern as the description box**
  (same card layout via `addPanelToCenterPanel`, same reader setup, same `JIPipeDesktopHTMLEditor`
  dialog flow).
- The metadata-change signal mirrors the proven `AuthorsChangedEvent` pattern (#753): a non-serialized
  runtime emitter on `JIPipeProjectMetadata`, fired only on an actual change, UI subscriptions hop to
  the EDT via `SwingUtilities.invokeLater`.
- No em or en dashes in code, Javadoc, comments, or user-facing strings.
- Tests only for non-trivial contracts.

## Approaches

- **Metadata change signal**: (a) a dedicated `MetadataChangedEvent` emitter on `JIPipeProjectMetadata`,
  mirroring `AuthorsChangedEvent` - chosen, it matches the existing project-scoped emitter pattern
  (compartment added/removed, graph changed, authors changed) and gives both the workbench (modified
  flag) and the overview (refresh) a precise signal; (b) a global JIPipe-wide service event - rejected,
  too heavy for a per-project concern; (c) refresh-on-tab-activation polling - rejected, it does not fix
  the reported bug (the page is open and visible while the agent writes).
- **HTML contract**: (a) accept HTML or plain text and wrap plain text via `new HTMLText(value)` in
  `convertParameterValue`, with the rule stated in schemas and the agents block - chosen, it matches how
  every other write path behaves; (b) auto-convert Markdown to HTML - rejected, silent conversion hides
  agent intent; (c) refuse plain text - rejected, hostile and inconsistent with the UI editors.
- **Live title**: (a) reuse the existing metadata fan-out (`onAcpMetadataChange` already runs on the EDT
  for the active record) and re-render the header when the title differs from the last shown one - chosen,
  no new plumbing; (b) a dedicated title-changed event from the session manager - rejected, the fan-out
  already carries the record id and the title is readable on the record.

## Design

### 1. MetadataChangedEvent (G1)

- `JIPipeProjectMetadata`: add `MetadataChangedEvent extends AbstractJIPipeEvent`,
  `MetadataChangedEventListener`, `MetadataChangedEventEmitter`, and a non-serialized runtime emitter
  field with getter - exactly mirroring the `AuthorsChangedEvent` trio in the same file.
- `JIPipeAutomationAPI.setProjectMetadata`: track whether any provided value actually changed
  (compare old and new for the scalar fields; the authors/acknowledgements comparison already exists).
  At the end, fire `metadataChangedEventEmitter` once when something changed. The authors path keeps
  its existing `AuthorsChangedEvent` (FAIR badge) - both events may fire for an authors change.
- `JIPipeProject.addAuthorsFromGlobalList` (the auto-save path): fire the metadata-changed emitter too,
  next to its existing authors-changed emit.
- `JIPipeDesktopProjectWorkbench` (next to the existing authors subscription): subscribe to the
  metadata-changed emitter with `SwingUtilities.invokeLater(() -> setProjectModified(true))`.
- `JIPipeDesktopProjectOverviewUI`: subscribe in the constructor to (a) the metadata-changed emitter and
  (b) the metadata's parameter-changed emitter (covers manual edits committed by the project settings
  sheet through reflection parameter access); both handlers run `refreshAll()` on the EDT. Unsubscribe
  in `dispose()`. No feedback loop: the overview's own edit dialogs write through direct setters (no
  event) and refresh themselves.

### 2. HTML contract for agents (G2)

- `JIPipeAutomationAPI.convertParameterValue`: add an `HTMLText` branch returning `new HTMLText(value)`
  (full HTML passes through, plain text is wrapped). This also makes `set_parameter` able to write the
  node description key `jipipe:node:description`, which currently refuses HTMLText entirely.
- `SetProjectMetadata` operation: schema descriptions of `description` and `summary` state the HTML rule;
  the operation description mentions it.
- `SetParameter` operation: the `value` schema description mentions that HTMLText parameters (for example
  the node description `jipipe:node:description`) take formatted HTML or plain text.
- `agents-block.md`: one rule line about HTML text fields.
- `jipipe-pipelines` skill: extend its `set_parameter` line with the HTML rule.

### 3. Live session title (G3)

- `JIPipeDesktopAIAssistantPanel`: track the last title shown in the chat header (EDT-only field, set
  wherever `updateActiveTitle` runs). In `onAcpMetadataChange`, after the session-control re-set, call
  `updateActiveTitle(record, handle == null ? null : handle.getRestoreResult())` when the record's title
  differs from the last shown one. In `sendPrompt`'s first-prompt title derivation, also refresh the
  header right away.

### 4. Summary card (G4)

- Same pattern as the description card, owner instruction:
  - a `summaryReader` JTextPane set up exactly like `descriptionReader`;
  - in `refreshCenterPanel`, before the description block: when the summary is non-empty, add the card
    with `addPanelToCenterPanel(icon, "Summary", summaryReader, edit button)` and fill the reader;
    when empty, add a "Write a summary" tip card to the tips grid (it mentions the FAIR check) with an
    edit button;
  - `editProjectSummary()` mirrors `editProjectDescription()`: `JIPipeDesktopHTMLEditor` (Full mode,
    with scroll bar), dialog title "Edit project summary", on OK
    `getProject().getMetadata().setSummary(new HTMLText(editor.getHTML()))` and `refreshCenterPanel()`.
  - Icon: an existing 32px resource distinct from the description's `status/messagebox_info.png`
    (builder picks a sensible one).

## Tests

- `convertParameterValue` HTMLText: full HTML passes through unchanged, plain text is wrapped into a
  complete HTML document (in `AutomationUtilityHelpersTest`).
- `setProjectMetadata`: the metadata-changed event fires when a value changes and does not fire when a
  call changes nothing (in `ProjectMetadataOperationsTest`).
- No UI structure tests (policy).

## Verification

- `mvn -q -pl jipipe-core compile` clean; core test suite green.
- User verifies in the running app: agent metadata write updates the open overview live and marks the
  project modified; the chat header picks up the agent's session title without reopening; the summary
  card renders and edits; a node description written via `set_parameter` with HTML renders formatted.
