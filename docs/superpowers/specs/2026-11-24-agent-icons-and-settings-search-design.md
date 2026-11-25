# Agent icons in the agent lists + settings search (short design)

Date: 2026-11-24
Status: draft for approval
Scope: small change (one focused UI round on branch 1376-acp-client-and-ai-panel)

## Intent and why

Agents (ACP registry catalog agents + the built-in debug agent) are listed in
two places: the AI panel's agent picker (selector) and the AI settings store
page's agents section. Both lists show text only. The user wants the agents'
icons displayed in both lists, and a search field for the settings page's
agent list (the picker already has one).

## Where icons come from

- The ACP wire protocol (SDK 0.81.0) carries no icon: `agentInfo` is
  name/version/title only (`Implementation` in the SDK schema).
- The ACP registry catalog JIPipe already fetches and caches carries
  `iconUrl` per agent (`AcpAgentCatalogEntry.iconUrl`, may be null).
  Icons come from there, not from a live ACP session.
- The built-in debug agent has no catalog entry: it gets the fallback icon.

## Goals

- Both agent lists (picker + settings) render the agent icon.
- Icons are pre-resized at fetch time into the standard JIPipe icon sizes
  (16/24/32/64) and cached resized; Swing never scales on demand.
- The cached-icon lookup mirrors the `JIPipeResourceManager` interface style:
  `getIcon16/24/32/64(agentId)` returning a ready `ImageIcon`.
- The settings agents section gains a search field with the picker's filter
  semantics (case-insensitive match on name or id; reuses
  `JIPipeDesktopAgentPickerPanel.matchesFilter`).

## Non-goals

- No icon picker / custom user icons for agents (a later item if wanted).
- No icon changes to the AI capability cards (out of scope; agents only).
- No protocol work: no `_meta` icon conventions with agents.

## Approach (picked)

One small service class, `AcpAgentIconCache` (package
`org.hkijena.jipipe.api.acp`), plus wiring in the two lists.

- **Cache layout:** under the ACP user dir (`ai/acp-icons/<agent-id>/`),
  one PNG per standard size (`16.png`, `24.png`, `32.png`, `64.png`),
  written once when the icon is fetched. Keyed by agent id; a changed
  `iconUrl` in a refreshed catalog invalidates the entry (URL stored in a
  small `source.txt` marker per agent).
- **Fetch:** when a list is built, missing cache entries are fetched on the
  ACP runtime's background executor (never the EDT), resized from the
  downloaded image with Java2D at fetch time into the four sizes, and
  written to the cache. Rows repaint when their icon arrives (EDT via
  `invokeLater`).
- **Lookup interface (mirrors `JIPipeResourceManager`):**
  `getIcon16(agentId)`, `getIcon24(agentId)`, `getIcon32(agentId)`,
  `getIcon64(agentId)` -> `ImageIcon`: reads the cached PNG of that size;
  falls back to the built-in fallback icon (`actions/ai-chat.png` through
  `JIPipe.RESOURCES`) when the agent has no icon, the fetch failed, or the
  icon is not (yet) cached. Lookups are EDT-safe file reads; no Swing
  scaling at use time.
- **Wiring:** `JIPipeDesktopAgentListItem` gains an optional leading icon
  (both UIs share this row); the settings page's agent rows pass the loaded
  icon into `JIPipeDesktopCard.setHeader(icon, ...)`'s existing icon slot.
  The picker passes 16px icons, the settings page 24px icons (cards are
  larger).
- **Search:** the settings agents section gains a toolbar search field like
  the picker's (placeholder "Search agents", live filtering through
  `matchesFilter`), filtering all three row groups (installed, installable,
  unavailable) and hiding the section rows that do not match.

## Constraints

- No em/en dashes; registered IDs are stable string literals; headless
  tests only (no Swing interaction tests; the user verifies visuals by eye).
- Network fetches never run on the EDT (existing rule in the picker).
- The cache is best-effort: any fetch/IO failure falls back to the built-in
  icon silently (a missing icon must never break a list).

## What is left to the builder

- Exact fallback icon choice (proposed `actions/ai-chat.png`), the precise
  Java2D scaling hints, and the settings search field placement follow the
  existing picker patterns.
- Test names and the file layout of the new cache class.

## Deferred minors

Final-review triage (2026-11-24, after fix wave cebc334856 / 6dba325d5a). All CAN RIDE:

- Safe-id predicate duplicated (`AcpAgentRuntime.uninstallSync` + `AcpAgentIconCache.isSafeId`) - extract one shared helper (sweep).
- Narrow memo race: a `getIcon` read started before a store can memo the old icon until the next store or restart (cosmetic, sub-millisecond window; a generation counter would close it).
- Per-file atomicity: a lookup mid-store can pair a new 16 px with an old 24 px for one render (the marker-last ordering keeps freshness correct).
- Picker re-renders the whole list per arriving icon (fine at realistic catalog sizes; a per-row callback would be finer).
- Settings toolbar lacks the picker's bottom divider line - the same affordance renders differently (eyeball item).
- Empty catalog + blank query shows an empty grid while a section comment claims "the section says so" (pre-existing discrepancy, docs/eyeball item).
- `changedUpdate` on a plain JTextField is dead code (mirrors the picker's pattern; comment or sweep).
- Per-fetch `HttpClient` instantiation (pre-existing pattern, now reached less often).

## User bug wave 2026-11-25 (four bugs, all fixed on the branch)

- `24f261912b` OpenCode ACP session timeout: the installer dropped the registry's
  per-platform binary args (`opencode acp`), so the interactive TUI was spawned
  and never answered initialize. `AcpAgentBinary` carries args now; 13 of 23
  binary agents in the live registry were affected.
- `c08decbc63` Growing box under "Agents": the store page's plain GridBag scroll
  content does not track the viewport (wrapping text areas' self-referential
  pref widths), so the page grew with the pane and never shrank back.
  `JIPipeDesktopViewportTrackingPanel` (FormPanel machinery extracted) + headless
  regression test.
- `87ce551ae9` Version renders inline next to the agent name (card
  `setHeaderInlineMeta` + picker list item), and installed agents offer Chat
  next to Uninstall.
- `2a7aadb167` No icons: the registry serves icons only as SVG and the cache
  decoded via ImageIO alone (null → silent fallback for EVERY agent). New
  dependency `com.github.weisj:jsvg:2.2.0` (MIT; poms + dist-info.json +
  regenerated build scripts; jar + license also in jipipe-distribution-files
  62a4326a). SVGs rasterize onto a 128 px oversampling canvas; `currentColor`
  resolves to the theme's label foreground via the loader's pre-processor
  (jsvg's own default renders such glyphs WHITE, invisible on light cards).
  Suites: core 1985/0/0/2, launcher 173/0/0/2.

Additional deferred minors from this wave (all CAN RIDE):

- A theme switch mid-session does not re-tint already-cached `currentColor`
  icons: the tint resolves at fetch time and the PNGs live on disk until the
  icon URL changes (a re-fetch or cache clear re-tints).
- Other plain-panel scroll hosts may carry the same width ratchet (the project
  overview's center panel was not audited); a sweep could migrate them to
  `JIPipeDesktopViewportTrackingPanel`.

## Chat commands + unpresented protocol info (2026-11-25)

`a40606d899`: the chat's commands popup iterated the mock agent's hardcoded
`AcpDebugAgentProcess.COMMANDS` for every agent. ACP answers exactly this with
the `available_commands_update` session update (full-replace list, names
without the slash, optional input hints). The session handle now captures the
protocol's control-plane updates before the transcript path
(`AcpSession.captureProtocolState`): the command list (the popup reads it
live), agent-initiated mode switches and config option changes (previously
only client-initiated answers updated the state), and the session title. The
debug agent advertises its own commands through the same update; an agent
that advertises nothing shows a disabled note. Chain test pins the
advertising end to end.

Still NOT surfaced through the ACP GUI (the user's inventory question; all
CAN RIDE until one becomes a work item):

- `authMethods` from the initialize response: agents advertise their login
  methods (opencode: `opencode auth login`) and the protocol has
  `session/authenticate` - we surface neither, so an unauthenticated agent
  just fails prompts without guidance.
- Agent capabilities have no GUI consumers (`supportsLoadSession`, `supportsResume`,
  `supportsCloseSession`, `supportsMcpHttp`, `supportsEmbeddedContext`): the
  session list offers its actions regardless of what the agent supports, and
  attachment features are not gated on `promptCapabilities`.
- `session_info_update.updatedAt` is dropped (only the title is captured).
- `UnknownSessionUpdate` is silently ignored (correct per protocol; a debug
  log line would make agent extensions visible during development).
- Client-side `terminal/*` (agents running commands in client terminals) is
  not offered at all - a feature, not just display.
- The `session_info_update` title lands on the record, but the session list
  panel only re-reads it on its own refresh.
