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
- [x] Design (brainstorm, later): the x/y model itself. Agents struggle with it:
  they reason in screen pixels while the tools take graph grid cells. Proposal to
  work out: explicit coordinate spaces in the API (screen_x/screen_y vs
  grid_x/grid_y) with automated conversion (zoom level, canvas origin, scroll
  offset), and a multi-phase add/move flow where the agent is told about
  collisions (and out-of-view placement) and may request a capture/preview of
  where the node would land before committing the write.
  Brainstorm later; the description fixes in 5352f74e57 are the stopgap.
  DONE f9e7400979 (the agent placement protocol; design
  docs/superpowers/specs/2026-11-24-agent-placement-protocol-design.md, plan
  docs/superpowers/plans/2026-11-24-agent-placement-protocol.md): positions
  are explicit {column, row} grid-cell objects (no screen-pixel path to
  misuse); add_node/move_node run a tested two-phase flow (test returns the
  proposed spot, a collision reason and a capture - the region render with
  proposed/current outlines; commit re-validates against the current stored
  positions), a zoom gate pins the placement view to 1.0, and flat x/y
  parameters keep the old ungated behavior one release.
  Still open: whole-graph export_graph_image (H ranked #5), the live-canvas
  eyeball round (zoom gate against a real view, capture outlines, drag
  invalidation in both editor-open and editor-closed variants; the Task 12
  report lists them), and the parked whole-branch-review ruling (drag
  invalidation for editors opened after the last attach).
- [x] Evidence (screenshot 2026-11-23 18_55_42, Fusarium_01 graph): the agent
  built a CHAIN of five nodes bunched into one overlapping horizontal row -
  it cannot predict where the next node should go (no notion of the existing
  nodes' extents, incoming/outgoing edges, or free space). A smarter
  AUTO-PLACER would help: suggest_position (given the new node's connections,
  propose a free spot near its neighbors), or add_node auto-placing by default
  with the agent overriding explicitly. Same brainstorm as the x/y item; the
  real-session log analysis (ses_df67360e2ffeF5wtC2AQWLEHwa) will feed it.
  DONE f9e7400979 (same placement protocol): suggest_position proposes a free
  spot near the connected neighbors (right of the sources / left of the
  targets, footprint collision checks), add_node/move_node accept that
  position shape, and arrange_nodes adapts its stride to the actual node
  footprints.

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
  See also J (Skills make guidance discoverable instead of prompt-dependent)
  and K (instruction layers steer agents away from inventing Python/Jython
  workarounds).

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
- [x] Work the ranked list top-down. Remaining after item 1:
- [x] I-a. query_data returns empty results for cached slots that have data.
  DONE 70932ef272: root cause - queryData read only the LIVE slot of the
  project graph node, but a run executes on a COPY of the graph and stores
  outputs into the project cache, so live slots stay empty after any cached
  run (the cache was never consulted; describe_data/export_data resolve the
  cache first, hence the asymmetry the agent saw). Now cache-first with
  live-slot fallback; a slot with no data anywhere returns the describe_data
  error instead of a fake empty table. 3 new tests.
- [x] I-b. export_data must fail loudly. DONE 78c09a368e: root cause - every
  refusal (empty slot, unknown format, refused target) was returned as an
  {error} PAYLOAD, which the endpoint wraps as ok:true; only THROWN
  exceptions become real tool errors. export_data now throws for resolution
  failures / unknown format (listing accepted ids) / refused target, and
  written files get unique per-node-slot-entry base names (the constant
  "data" base name made exports to one dir overwrite each other). 5 new/updated
  tests.
- [x] I-c. set_parameter key errors should enumerate the node's available
  keys. DONE fc15941fa0: the not-found error now lists the node's parameter
  keys (sorted, capped at 30 + "and N more") and hints that sub-parameters
  need their full path.
- [x] I-d. arrange_nodes PREVIEW timed out for a 20-node compartment.
  DONE c3aa69d283: confirmed - dispatch runs the WHOLE operation on the EDT
  when requiresEdt() is true; during a run the preview queued behind the busy
  EDT until the client timed out. ArrangeNodes no longer requires the EDT:
  preview (apply=false) computes on the caller thread and writes nothing;
  only the apply branch bridges via invokeAndWait (writes + the single
  GraphChangedEvent). 2 new tests pin preview-writes-nothing off-EDT and
  apply-emits-one-event-on-EDT.
- [ ] I-e. Schema stability across snapshots: remove_node's argument was
  renamed `node` -> `node-id` between 2566 and 2596; renaming persisted
  tool schemas breaks caching clients. PROPOSED: keep old names as
  deprecated aliases for one release cycle (user veto pending).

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

## J. Agent procedural knowledge: the MCP Skills extension SEP-2640 (design finding, brainstorm later)
- [ ] Finding (user, 2026-11-24): MCP tells an agent WHAT it can do (tools);
  Agent Skills teach it HOW to do it correctly (workflows, conventions,
  debugging practices). A skill is a SKILL.md plus reference/example files,
  discovered by name and description and loaded on demand (progressive
  disclosure) instead of filling the context with documentation for every
  possible operation.
  VERIFIED 2026-11-24: SEP-2640 "Skills Extension" accepted 2026-09-01 (beta).
  Extension id io.modelcontextprotocol/skills, advertised during capability
  negotiation; methods skills/list (paginated; each entry = SKILL.md URI +
  verbatim frontmatter + full file manifest with SHA-256 digests and sizes, or
  "dynamic" for generated content) and skills/get (one entry by URI; MUST answer
  even for skills a server does not list). Built ON the existing Resources
  primitive (skill files are resources; optional resources/directory/read).
  Advisory interoperability limits: 512 files / 16 MiB per skill. Client support
  still sparse: OpenAI's importer matches it, MCP Inspector has client support,
  C# SDK and FastMCP support are open issues.
- [ ] Candidate JIPipe skills (from the finding): workflow-authoring,
  image-analysis, project-maintenance, debugging, data-management. DESIGN RULE:
  do NOT encode the node catalog in skills - the runtime knows nodes,
  parameters, and data types dynamically (MCP tools/resources); skills carry
  stable procedural knowledge only. Skills are instructions, not privileged
  commands: treat remote skill content as untrusted.
- [ ] Recommended dual access path: serve the native extension for compatible
  hosts AND fallback MCP tools (e.g. list_guides / get_guide) from the SAME
  skill files, no duplicated documentation.
- [ ] The finding's closing question, answered: JIPipe's MCP layer IS embedded
  in the running app (the broker fronts per-instance endpoints of open
  projects; AutomationContext carries the live project). Project-specific
  skills could be generated dynamically, but per the caution keep them to
  stable conventions; the live graph stays queryable through tools.
- [ ] Our concrete surfaces: MCPBrokerServer would advertise + serve the
  extension. Our pinned SDK is io.modelcontextprotocol.sdk:mcp:2.2.0 - VERIFY
  whether it supports protocol extensions at all (the TypeScript SDK only
  shipped ext/skills in 2.4; may need to implement the methods by hand).
  Same skill files could then shorten tool descriptions: the session log showed
  tool signatures re-fetched at 2.6% of the whole log, and progressive
  disclosure beats long descriptions.
  Fits existing items: F (a KDB entry "needs prompting" - skills are
  DISCOVERABLE guidance, no prompting needed), H (the how-layer above the tool
  layer), and the x/y + auto-placer guidance could live in a
  workflow-authoring skill. Brainstorm later.

## K. Steering agents to JIPipe instead of Python (instruction layers, brainstorm later)
- [ ] Finding (user, 2026-11-24): instructions steer, tool availability decides.
  Three layers:
  (1) PROJECT instructions: AGENTS.md at the project root - use JIPipe and its
  MCP tools for image analysis; do NOT implement analysis in Python, ImageJ
  macros, or shell scripts; explain the gap and ask before switching; Python
  only when explicitly requested or for JIPipe/plugin development itself (keep
  the two audiences separate).
  (2) CLIENT/SESSION instructions: ACP v2 session.systemPrompt. VERIFIED
  2026-11-24: the agent advertises session.systemPrompt; the client sends
  {mode: "append"|"override", content: [text blocks]} on session/new and
  session/resume; system-level weight (more than user turns); it does NOT
  change tool availability, MCP servers, or permissions; "override" additionally
  requires session.systemPrompt.mode.override to be advertised; resume should
  resend the same prompt.
  (3) Make the preferred path easy and gate the alternatives: restrict or
  approval-gate the agent's Python/shell tools for analysis sessions where the
  client allows it.
- [ ] AGENTS.md is the portable project-instruction convention (CLAUDE.md only
  for agents that expect it); neither is part of ACP itself, and all
  instruction layers are nudges, not guardrails. Under systemPrompt override,
  agents MAY still inject workspace context such as AGENTS.md and skill
  listings (the spec says so explicitly).
- [ ] Our surfaces: JIPipe is the ACP CLIENT for launched agents
  (AcpSessionManager builds session/new). VERIFIED: we send NO systemPrompt
  today, so layer 2 needs capability detection plus sending support. Our MCP
  permission system already gates OUR tools per operation (Allow/Ask/Deny/Hide);
  the missing piece is influencing the AGENT'S OWN tools (shell/Python), which
  ACP does not let a client restrict.
- [ ] Directly attacks item F's failure class (the agent invented a Jython
  workaround after misreading the environment system): layers 1+2 say what to
  prefer, layer 3 plus F's environment query tools remove the reason to
  wander. Brainstorm later with F (same category: agent guidance).
## L: Agent install feedback (user report 2026-11-24, follow-up round)

- [ ] Clicking "Install" on the settings agent list gives NO visible
  feedback: the install runs in the background and works, but the user
  cannot tell anything happened (they retried and only later found out it
  worked). Wanted: (a) a confirmation dialog when an install starts (name +
  what will be installed), (b) an explicit refresh of the agents list when
  it completes (the post-install rebuild exists but evidently does not
  always fire or is not visible - root-cause which). Related surface:
  `AcpAgentInstallRunner.installAsync`, the settings store page's
  `afterInstall` callback. Same shape likely applies to Uninstall.
