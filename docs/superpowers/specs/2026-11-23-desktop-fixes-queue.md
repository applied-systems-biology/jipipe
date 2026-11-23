# Desktop/AI fixes queue (from the user's manual testing, 2026-11-23)

Status legend: [ ] open, [x] done

## A. Agent row spacing (screenshot 1)
- [x] Agent rows: the header's titleRow is a FlowLayout (8px leading gap, stretches
  to full width) and centered subtitles inside it -> title starts 19px in, 11px
  above it, subtitle is indented to the title's midpoint instead of the left edge.
  Probe: /tmp/opencode/acp-debug SpacingProbe (row height 64, title x=19 y=11,
  subtitle x=79). Expected: title at the card's padding inset, subtitle under it
  at the same left edge.
  DONE 567750c228: FlowLayout hgap applies BEFORE the first component (title row
  and footer now hgap 0 + struts), and BoxLayout aligns children relative to the
  LARGEST sibling alignment (every child of the two BoxLayouts carries the left
  alignment). Regression tests pin title/subtitle/body at x=11.

## B. Statistics page composition (screenshot 2)
- [x] CARD-mode content alignment: a body JLabel spans the full card width, so
  "CUDA" renders at the card's horizontal center (probe: x=269 of 560) - the red
  arrows' "low padding". Expected: a left-aligned value line with padding.
  DONE in 567750c228 (body children carry the left alignment).
- [x] Composition: single-value info cards (span 3) and full-width chart cards
  mix with ragged rows (one 3-span card alone in a row); headings are tiny bold
  headers over a striped strip. Rework the statistics page's card composition
  (value cards compact, chart cards full width, consistent paddings).
  DONE 3946dbfb7a: value cards on the card grid (min 260), chart cards full
  width below, scroll owned by a FormPanel (tracks viewport width), hand-tuned
  inner paddings removed.
- [x] Statistics cards should use the card grid where appropriate (they currently
  keep the JIPipeDesktopRow span system). DONE 3946dbfb7a (value cards; charts
  deliberately stay full width).

## C. Agent coordinate confusion (agent session, real case)
- [x] The agent confused screen coordinates with graph coordinates: add_node with
  screen-pixel x/y placed a node far outside the visible graph. It then tried
  arrange_nodes instead of move_node on the single node.
  Expected: add_node/move_node document (and enforce/report) that x/y are GRAPH
  CANVAS coordinates; the tool result should make an out-of-view placement
  obvious (e.g. report the resulting bounds), and the guidance should say
  "move_node the node into view" rather than "arrange the whole graph".
  DONE 5352f74e57: both tools' schemas say graph grid cells; add_node's result
  echoes x/y; the descriptions split the jobs (move_node = one node, arrange =
  whole compartment).
- [ ] Brainstorm (separate round): guide the agent to better node organization.
  DEFERRED by the user ("brainstorm, later").
- [ ] Design (brainstorm, later): the x/y model itself. Agents struggle with it:
  they reason in screen pixels while the tools take graph grid cells. Proposal to
  work out: explicit coordinate spaces in the API (screen_x/screen_y vs
  grid_x/grid_y) with automated conversion (zoom level, canvas origin, scroll
  offset), and a multi-phase add/move flow where the agent is told about
  collisions (and out-of-view placement) and may request a capture/preview of
  where the node would land before committing the write.
  Brainstorm later; the description fixes in 5352f74e57 are the stopgap.
- [ ] Evidence (screenshot 2026-11-23 18_55_42, Fusarium_01 graph): the agent
  built a CHAIN of five nodes bunched into one overlapping horizontal row -
  it cannot predict where the next node should go (no notion of the existing
  nodes' extents, incoming/outgoing edges, or free space). A smarter
  AUTO-PLACER would help: suggest_position (given the new node's connections,
  propose a free spot near its neighbors), or add_node auto-placing by default
  with the agent overriding explicitly. Same brainstorm as the x/y item; the
  real-session log analysis (ses_df67360e2ffeF5wtC2AQWLEHwa) will feed it.

## G. Agent picker lists un-installed agents (+ follow-ups)
- [x] Only one agent installed, yet all catalog agents appeared in "Choose
  agent" with Start/Switch. The runtime's launchConfigFor resolved an npx/uvx
  config whenever the launcher existed, without an install.
  DONE: AcpAgentRuntime.launchConfigFor gates on isInstalled (fixed for the
  picker, the New-session shortcut, and session restore in one place). The
  picker lists only installed agents, and shows a hint + "Open AI settings"
  button when only the built-in debug agent is available. The dead
  AcpAgentStoreRow (+ its test, which pinned the old wrong contract) is gone.
- [ ] FOLLOW-UP (dead end discovered): the store's Install only supports
  BINARY distributions (AcpAgentInstaller.install throws for npx/uvx), but
  isInstallable()/the row offer "Install" for every package agent - and the
  whole 46-agent registry is npx-only. So "install through the settings
  screen" cannot actually install anything today. Needs an npx/uvx install
  path (run `npx --yes --package <pkg>` to materialize it + record the
  install) or the store must stop offering it.

## F. Agents misunderstand the environment system (live bug report)
- [ ] A live agent session falsely claimed "Python is disabled based on
  parameter" and switched to Jython. The environment system (Python
  environments, artifact packages) is opaque to agents.
  Candidate fixes (user's directions, to weigh in the brainstorm):
  - point the MCP tool descriptions at the environment parameters (where an
    agent can SEE the enabled environments and their settings);
  - add functions to QUERY the available artifact packages (what is installed
    / installable per environment);
  - a KDB (intranet knowledge base) entry may also help, but the agent likely
    needs to be PROMPTED to check it.
  Brainstorm later with the x/y item (same category: agent guidance).

## H. MCP tool-layer improvements (evidence: real 5-day agent session)
- [x] Evidence base collected: the user's real session log
  (~/Downloads/session-fa51f5b7-...md, 24.8k lines, 225 MCP calls) was mined.
  Findings + ranked actions: `2026-11-23-mcp-session-log-analysis.md`.
  Headlines: set_parameter conversion broken for lists/enums (hard blocker);
  mutations silently no-op under load; query_graph ignores the compartment
  filter (byte-identical 29.8 KB payloads); the reconnect gap cost 11% of the
  whole session log in duplicated transport boilerplate; describe_data dumps
  132 KB base64 previews inline; export_graph_image missing (6-8 calls per
  compartment today). What worked: one-shot query_graph, screenshot pipeline,
  job-status progress, structured errors.
- [x] Item 1 DONE: set_parameter conversion fixed (8b0cb21c22) - the second
  agent's bug list confirmed the root causes independently. See the analysis
  doc's cross-check section for the merged findings.
- [ ] Work the ranked list top-down. Remaining after item 1:
- [ ] I-a. query_data returns empty results for cached slots that have data
  (Cellpose ROI/Labels, ResultsTableData outputs) while export_data writes
  the full data - clients cannot inspect cached data without exporting.
- [ ] I-b. export_data must fail loudly: reject uncached slots with a hard
  error (currently ok-shaped payload, zero files written), surface tool
  failures as MCP errors (invalid format came back inside the payload), and
  use unique filenames when multiple exports target one dir (silent
  overwrite).
- [ ] I-c. set_parameter key errors should enumerate the node's available
  keys (or the nested prefix): flat `custom-annotation-matching` fails,
  the working key is `jipipe:data-batch-generation/custom-annotation-matching`.
- [ ] I-d. arrange_nodes PREVIEW timed out for a 20-node compartment
  (advertised as cheap) - profile or bound it.
- [ ] I-e. Schema stability across snapshots: remove_node's argument was
  renamed `node` -> `node-id` between 2566 and 2596; renaming persisted
  tool schemas breaks caching clients. Consider aliases or a deprecation
  window (release-process consideration).

## E. Copy-instructions button missing on the MCP capability card (screenshot)
- [x] The AI store's MCP capability card shows only the Ready chip + Configure
  button; the "Copy instructions for agent" button is gone.
  DONE 58d3e9c232: the button was never missing from the component tree - the
  card column is narrower than the footer's one-row width (303px vs 357px), so
  FlowLayout wrapped it to a second row that the card's height math did not
  reserve: it was laid out below the footer's bottom edge (present, invisible).
  The footer now reports its wrapped height for the width it will get, and the
  card's preferred size never reports less than its height at its actual width.
- [x] The agent rows show no action buttons (Debug agent row has no Chat button):
  VERIFIED NOT REPRODUCIBLE in the current code (the debug row lays out the
  Chip + Chat footer right-aligned at 1000px and 900px). The screenshot predates
  the session's card commits; re-check by eye after the rebuild.

## D. move_node does not refresh the compartment view
- [x] After move_node the node's new position is not shown in the open
  compartment/pipeline editor until the user re-opens the compartment. Expected:
  the operation's graph change event repaints/relayouts the open editor like any
  other graph mutation.
  DONE a2bd56ab3b: root cause - the automation location write emitted no
  JIPipeGraph.GraphChangedEvent (the canvas applies stored positions only in its
  graph-changed handler; the drag path needs no event, the remote write does).
  move_node and arrange_nodes(apply) emit exactly one event; pinned by tests.