# AI assistant panel: hamburger menu and context-file notice

Date: 2026-11-26
Status: approved design (small change), pending implementation
Branch: 1376-acp-client-and-ai-panel (joins MR !220)

## Intent and why

The AI assistant panel's header and prompt row grew one-off buttons: the
header carries the gear ("Open AI settings") and the "New" agent picker, and
the prompt row carries the export-transcript and transfer buttons. Each is
used rarely, and together they crowd a panel whose main job is reading the
conversation and typing a prompt. The actions move into one hamburger menu in
the header; the freed surfaces go away. Additionally, the agent-context
provisioning writes files (instruction file plus seven skills) into the
session's directory on session start, and nothing in the UI tells the user
that these files exist or why - a first-time user opening the project folder
after a session is surprised by them.

## Goals

- Header: back arrow, title + meta, and a single hamburger button
  (`actions/hamburger-menu.png`, already shipped in dark and light resources).
  The gear and the "New" button disappear from the header.
- Prompt row: the export-transcript button and the transfer (hand-over) button
  disappear. Attach, commands, model picker, agent label, usage, send stay.
- The hamburger menu carries the moved and new actions, grayed when no session
  is active:

  ```
  New session                >  (one item per agent, as today's "New" popup)
  Open AI settings              (today's gear action)
  -
  Transfer to another agent
  Export session transcript  >  (as JSON / as Markdown)
  Open session folder           (the session record's cwd, via
                                 UIUtils.desktopOpenFile)
  Rename session
  ```

- A UI notice on fresh sessions explains the provisioned context files.

## Non-goals

- No changes to the operations themselves (transfer, export, provisioning);
  only their entry points move.
- No shortcut-registry entries for the menu items.
- No changes to the session list card's own affordances (its "Open AI
  settings" chip stays).
- The session list card keeps working as today; with the header's "New" gone,
  the menu's "New session" submenu is the way to start a session from there.

## Approaches considered

- **Hamburger menu in the header (picked).** The user specified it; it matches
  the "less common and advanced options" framing and clears both surfaces.
- Menu anchored in the chat toolbar instead. Rejected: the toolbar is the
  prompt area; the user asked for the header, and the header is shared by the
  list card where toolbar items make no sense.
- Keep the gear next to a new menu. Rejected: the user asked for the gear to
  go; the menu carries the same action.

## Design decisions

- **Menu construction.** Built in `JIPipeDesktopAIAssistantPanel`'s header
  (which serves both the list and chat cards). Items that need an active
  session (transfer, export, open folder, rename) are disabled on the list
  card. "New session" reuses the existing per-agent items; "Open AI settings"
  performs the exact action of the removed gear.
- **Rename session** is new: a title prompt dialog seeded with the record's
  title, persisted on the session record (existing `title` field), and the
  header title and session list refresh. Empty input keeps the old title.
- **Open session folder** opens the active record's cwd with
  `UIUtils.desktopOpenFile`; the action is disabled when the record has no
  cwd.
- **Context-files notice (fresh sessions only).** On opening a session with
  an empty transcript (the same condition as the existing "You can now type
  ..." guidance), a second UI notice states, per the launched agent's
  convention, which files were created and that the agent needs them, e.g.:
  "JIPipe created AGENTS.md and seven JIPipe skills in .opencode/skills/ for
  this session. The agent needs these files to work with your project."
  The convention comes from the record's launch config resolved through
  `AcpAgentConventions.forLaunchConfig` (GENERIC wording when unresolvable:
  "an AGENTS.md and a skills folder in the session directory"). UI-only
  entries never enter the transcript, so restored sessions stay clean.
- **No regression to the removed buttons' shortcuts or behavior:** the export
  menu keeps its JSON/Markdown items and save-dialog behavior; transfer keeps
  the existing hand-over picker flow.

## Constraints

- No Swing interaction tests; the user verifies by eye (project ruling).
- No em dashes or en dashes in code or strings.
- The change lands on `1376-acp-client-and-ai-panel` and joins MR !220.
- `JIPipeDesktopAcpChatUI` is used only by the assistant panel, so removing
  its export and transfer buttons affects exactly the screenshotted surface.

## Left to the builder

- Exact menu ordering and grayed-item grouping.
- Tooltip and menu-item texts (plain hyphens).
- Notice wording polish within the decided content (file names, skills
  directory, count, and the "needed so the agent works as expected" sentence).
- Whether the rename dialog lives in the panel or reuses a generic title
  prompt helper, following existing panel patterns.

## Implementation record

Implemented on `1376-acp-client-and-ai-panel` in three commits: `3369c0f01c`
moved the export and transfer actions out of the prompt row into the panel,
`0e15676777` replaced the header's gear and "New" button with the single
"More actions" hamburger menu (new session submenu, the "Open AI settings"
deep link, transfer, JSON/Markdown export, open session folder, rename), and
`d0c07f55e7` (task 3) added the fresh-session context-files notice. The
notice runs under the same condition as the existing "You can now type..."
guidance entry (the record's transcript is null or empty) and appends a
second UI-only NOTICE entry, composed by the headless helper
`AcpContextFilesNotice.text` from the record's own launch config resolved
through `AcpAgentConventions.forLaunchConfig` (null config or unresolvable
id yields the GENERIC convention, so the panel needs no own null branch):
it names the convention's instruction file and skill root and the number of
provisioned skills (`AcpAgentContextProvisioner.SKILL_IDS.size()`), e.g.
"JIPipe created AGENTS.md and seven JIPipe skills in .opencode/skills/ for
this session. The agent needs these files to work with your project."
UI-only entries never enter the record's transcript, so restored sessions
show neither notice.

Final review and fix wave: the whole-wave review returned "with fixes" with
one Important finding: the fresh-session notice rendered synchronously at
open time, before provisioning had run, so a failed open showed a false
"files were created" claim. Fix commit 87a9a15163 moves the notice into the
open job's success callback (a failed open can no longer reach it; the
guidance entry stays at open time), rewords the test comment that carried the
same false premise, fixes a stale toolbar comment, and adds a debug log for
the swallowed config-resolution failure. Scoped re-review: all findings
addressed, no new breakage. Verification: core suite 2072 run, 0 failures,
2 known env-conditional skips; launcher suite 173 run, 0 failures.

Deferred minors riding after this wave (cosmetic; fold into the next change
touching the same file):

- AcpContextFilesNotice Javadoc and the test class Javadoc still say "the
  session manager's error from a failed open" persists into the transcript;
  it does not (the manager throws without appending). Comment sweep only.
- JIPipeDesktopAIAssistantPanel ~604: an orphaned duplicate Javadoc block for
  ensureProjectDirectoryForAgent (pre-existing). Cosmetic.
- The working-row spinner label is generic ("The agent is working..."); the
  header meta above it still names the agent. Revisit only if missed.
- The export submenu items dropped the icons the old prompt-row menu had
  (builder latitude).
