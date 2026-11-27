# AI capability and terms unification - design

Date: 2026-11-27
Status: approved (design), pending plan
Branch: `1376-acp-client-and-ai-panel`

## Intent and why

The embeddings rework made the embedding model a prepackage: release packages ship
`embedding-model-bundle/` (model files plus a regenerated embedding database) next to
the application, and the capability registry, the service layer, and the search baseline
all know how to consume it. User testing on a dev IDE machine then exposed two problems:

1. The remediation path is broken: the embedding capability card says "Set up available",
   the install dialog opens, and clicking Install does nothing.
2. Availability is decided twice. The capability registry (artifact probe OR verified
   bundle probe) and the service gate (`hasConfiguredAndReadyEmbeddingModel`, with its own
   bundle shortcut and its own cached-artifact check) are two parallel implementations of
   "is the default embedding model available". They agree today, but they can drift.

Separately, the first-run "AI setup" dialog (terms checkbox + embedding model config +
artifact download, shown as a modal from the start-model actions) is obsolete: everything
it did has moved into the AI store settings page (enable-AI toggle, capability cards with
live status and Set up, agent list, embedding override sheet). The owner ruled the dialog
should not trigger anymore.

The owner also re-scoped the terms (the consent statement): they are the "back off"
switch for the surfaces that can do real harm - external agents acting on the project
(ACP sessions) and the MCP automation layer - not for the embedding model, which is a
local utility model for search. The terms dialog uses the modern dialog system
(`JIPipeDesktopDialogs.builder`, #1341) and has space for practical tips (make backups,
monitor the agent, ...).

## Verified current state

- Capability registry (`api/capabilities`): definitions in
  `StandardSettingsPlugin.registerCapabilityDomains()`: `ai:embedding` (no requirements),
  `ai:mcp` (requires `ai:embedding`), `ai:acp-client` (requires `ai:mcp`),
  `acp:agent` (no requirements). Status resolves on demand; BLOCKED carries the deepest
  missing requirements.
- `ai:embedding` providers in `AIPlugin.register()`:
  - `JIPipeArtifactCapabilityProvider(DEFAULT_EMBEDDING_ARTIFACT_PREFIX)` (kind ARTIFACT):
    AVAILABLE when the local artifact repository holds an installed artifact whose full
    id starts with `cn.ac.baai.bge_small_en:`; carries an artifact install hint.
  - a CUSTOM provider: AVAILABLE when `EmbeddingModelBundle.resolveValidated()` yields a
    bundle whose manifest model id matches the default coordinate prefix. No install
    hint (the bundle ships with the package).
- Service gate: `JIPipeAIServiceComponent.hasConfiguredAndReadyEmbeddingModel()`:
  default query + `isDefaultEmbeddingModelBundleAvailable()` (own bundle check), else
  cached artifact must be LOCAL; non-artifact environments fall back to
  `environment.isValid()`. Used by the first-run dialog gate, the node database search,
  `JIPipeAINodeDatabaseSearch`, and `KnowledgeService.packagedVectorLane()`.
- Model start: `resolveAndApplyArtifactConfiguration` prefers the bundle
  (`tryApplyEmbeddingModelBundleConfiguration`), falls back to artifact resolution and
  download. The node database search auto-starts the model on demand
  (`JIPipeNodeDatabase.triggerEmbeddingModelStartIfNeeded`).
- First-run dialog: `JIPipeDesktopAISetupDialog.checkFirstTimeSetup(workbench)` gates
  `JIPipeDesktopAIManager.startEmbeddingModel()` (AI statusbar item) and
  `JIPipeDesktopAIMonitorOverviewPage.onStartModel()` (AI monitor). Its terms checkbox
  gates its OK button; nothing is persisted. Its `ModelConfigurationComponent` has no
  other user.
- Install dialog: `JIPipeDesktopCapabilityInstallDialog`. Rows come from
  `JIPipeCapabilityRegistry.planInstall(requestedId)`: `rows()` lists the requested
  capability plus its missing requirements (discovery order, each row carries ranked
  candidates and a preselected provider); `installOrder()` lists the missing
  REQUIREMENTS in topological order and excludes the requested capability itself (a
  pinned, documented contract, tested in `JIPipeCapabilityRequirementPlanTest`).
- The dead Install, root causes (both verified):
  1. The footer action "Install & Re-enable" iterates only `plan.installOrder()`. For a
     leaf capability (`ai:embedding`, no requirements) the order is empty, so the button
     installs nothing and closes the dialog. Deterministic on every machine. (The MCP
     card's Set up only works because there `installOrder` happens to contain the
     embedding row.)
  2. The per-row Install button is enabled iff `remoteArtifact()` resolves, which calls
     `queryPreferredCachedArtifact(prefix + ":*")` on the startup-populated artifact
     cache. The startup cache fill (`JIPipeServiceDefaultInitializer` ->
     `updateCachedArtifacts`) swallows network failures, so after an offline start the
     button is silently disabled: no reason, no refresh.
- The default artifact repository (`https://applied-systems-biology.github.io/jipipe-artifacts/index.json`)
  publishes `cn.ac.baai.bge_small_en:1.5-*`, so a working install button is sufficient
  for the dev singular install.
- Distro packaging is wired: `.gitlab-ci.yml` clones `jipipe-distribution-files` and
  `git lfs pull`s `scripts/embedding-model-bundle/**` (fail-hard) before the packaging
  steps; the CI base image now carries python3 (the embedding-DB phase) and xvfb (its
  headless-launch fallback).
- Search baseline: `JIPipeEmbeddingDatabase.loadUserCache` prefers the bundle's
  `embeddings.db` (release packages) and falls back to the classpath resource (dev).
  Disk cache overlays on top.
- MCP enable paths:
  - The settings sheet's "Enable MCP" checkbox and the AI monitor's enable-and-start
    confirm both write the parameter, and the parameter change event is consumed by the
    GUI launcher's subscriber (`GuiCommand.onEnableSettingChanged`, EDT), which starts or
    stops the layer. This is the single live-toggle seam.
  - The capability install dialog's re-enable step writes the SETTER
    (`MCPApplicationSettings.setEnable(true)`) directly, bypassing the change event.
  - Launch-time requests (`--mcp` flag, auto-start, enable setting at launch) start the
    layer without any dialog.
- Single agent session entry: `JIPipeDesktopProjectWorkbench.startAIChatSession(config)`
  routes to the AI panel (used by the agent picker and the AI store page).
- Modern dialog system: `JIPipeDesktopDialogs.builder(parent, title)` with `message`,
  `content(JComponent)`, `buttons(Button...)`, `cancelable`, `size`, and `show()`.
  Long-running installs already present through `JIPipeDesktopRunExecuteUI.runInDialog`.

## Requirements (owner)

1. Dev environment: the singular install (download the embedding artifact) must work;
   the embedding model itself is not provided in dev. After a dev install, the search
   baseline remains the classpath database, so when search-engine improvements land, an
   index rebuild (the existing "Build AI embedding index" tool) is expected. This is a
   documented consequence, not code.
2. Distribution users: embedding pre-supplied (bundle), capability reported available
   from the bundle, indices up to date, no re-index. Already wired end to end; this
   design must not break it and must keep the bundle provider intact.
3. The first-run AI setup dialog must not appear anymore; the AI store settings page is
   the only setup surface.
4. Terms (consent) are required at the first harmful moment: starting an ACP agent
   session, or enabling MCP. The embedding model is explicitly out of scope for terms.
   The dialog is the modern system, with tips, and doubles as the user's back-off point.

## Goals, non-goals, anti-goals

Goals:

- One authority for "is the default embedding model available": the capability registry.
- The capability install dialog installs what it promises, including the requested leaf
  capability, and never offers a silently dead button.
- The first-run dialog is deleted; start-model actions deep-link into the AI store page
  when the model is not ready.
- Terms consent, persisted once, asked at agent session start and at MCP enable moments,
  with tips, on the modern dialog system.
- All long-running work (artifact downloads) keeps flowing through the run executor UI.

Non-goals:

- No changes to distro packaging, bundle layout, or manifest schema.
- No changes to the capability registry's semantics: `installOrder()` keeps excluding the
  requested capability; the requirement graph and status states stay as they are.
- No terms gate on the embedding model, model start, or search.
- No permission-system changes (the MCP Allow/Ask/Deny machinery is untouched).
- No revoke UI for the terms flag (declining at the dialog is the back-off moment; a
  revoke control can ride a later change if wanted).

Anti-goals (would make this a failure even if it technically works):

- Replacing one modal with another modal on every AI touchpoint.
- A capability system that reports "available" while the service gate disagrees (or vice
  versa) for the default embedding model.
- An install button that closes a dialog without installing or explaining.

## Design decisions

### D1. The registry becomes the authority for the default embedding model

`JIPipeAIServiceComponent.hasConfiguredAndReadyEmbeddingModel()` delegates the
default-artifact case to the registry:

- When the effective environment's artifact query equals
  `AIPlugin.DEFAULT_EMBEDDING_ARTIFACT`, return
  `JIPipe.getCapabilities().getStatus(<embedding capability id>).state() == AVAILABLE`.
- Otherwise keep the current behavior (cached artifact must be LOCAL for other queries;
  `environment.isValid()` for non-artifact environments).

This deletes `isDefaultEmbeddingModelBundleAvailable()` and collapses the duplicated
bundle + artifact logic into the registry's OR-combined providers (artifact probe or
verified bundle probe), which is exactly the previous semantics of the default branch.
Introduce a shared string-literal constant for the capability id (see D7) instead of
scattering `"ai:embedding"`.

Verified equivalent during design review (the builder flagged a possible drift): the
current default branch is
`queryPreferredCachedArtifact(DEFAULT_EMBEDDING_ARTIFACT) instanceof JIPipeLocalArtifact`
with NO OS/CPU classifier filter, and the artifact provider's boundary check
(`fullId.startsWith(prefix + ":")`) matches the same `cn.ac.baai.bge_small_en:*` glob.
`queryPreferredCachedArtifact` selects among the matched set; the probe only asks whether
any member of that same set exists locally. So "installed default artifact" is the same
predicate on both sides, and the bundle case is added by the OR, not subtracted. No
characterization test is required.

### D2. The install dialog installs the requested capability

`JIPipeDesktopCapabilityInstallDialog.installRemaining(plan)` collects artifacts from ALL
still-present rows, ordered as: `plan.installOrder()` rows first (requirements before
dependents), then any remaining present row (which is the requested capability itself,
excluded from `installOrder()` by contract). Rows whose chosen candidate resolves no
remote artifact (the MCP service row) contribute nothing and are covered by the existing
re-enable step.

Verified during design review: `JIPipeDesktopRunExecuteUI.runInDialog` is NON-blocking
(it enqueues the run and returns; its own dialog closes on the finished event). The
after-install steps (MCP re-enable, store refresh) therefore run on the run's finished
event (the same `subscribeLambdaOnce` pattern), not inline: inline they would execute
while the download is still running, and the refresh would show the card still
uninstalled - reading exactly like the reported "Install does nothing" bug.

Extract the pure part for testability: a static helper that maps a plan to the ordered
capability ids to install (installOrder first, remaining rows appended). The dialog maps
ids to rows and rows to artifacts as today.

### D3. The install dialog never offers a silently dead button

- On open, the dialog enqueues one artifact cache refresh
  (`JIPipe.getArtifacts().enqueueUpdateCachedArtifacts()`) and re-resolves every row's
  button state when the update event lands (subscribe to the artifacts service's updated
  event; unsubscribe when the dialog closes).
- A row whose artifact still cannot resolve renders its Install button disabled with the
  reason visible near the button (tooltip is acceptable; no assumed text sizes). The row
  button is a convenience, not a recovery path: on an offline machine reopening the
  dialog (which re-refreshes) is the working path. No "download anyway" action.
- A row whose chosen candidate carries no artifact (the MCP service row of a chain)
  renders its Install button disabled with the reason that the row is covered by the
  re-enable step, so the "never a silently dead button" contract holds for non-artifact
  rows too.
- The artifact transport is unchanged: `JIPipeArtifactRepositoryApplyInstallUninstallRun`
  presented via `JIPipeDesktopRunExecuteUI.runInDialog` (the run executor UI dialog).

### D4. The first-run dialog is deleted

Delete `JIPipeDesktopAISetupDialog` and `ModelConfigurationComponent` (its only user).

The two start-model gates change behavior:

- `JIPipeDesktopAIManager.startEmbeddingModel()` and
  `JIPipeDesktopAIMonitorOverviewPage.onStartModel()`: when
  `hasConfiguredAndReadyEmbeddingModel()` is false, deep-link the AI store settings page
  (`openSettingsSection(APPLICATION, JIPipeDesktopAIStoreApplicationSettings.ID)`) and
  return. The capability cards there show exactly what is missing (no intermediate
  dialog). When true, start the model as today. No terms check (D6).
- Ride-along: `JIPipeDesktopAIManager.openAISettingsSection()` currently deep-links the
  absorbed sheet id `org.hkijena.jipipe:ai`, which is no longer a legal deep-link target
  (the capability card's Configure action already uses the store page id). Retarget it to
  the store page id.

### D5. The capability install dialog asks terms before re-enabling MCP

In `installRemaining`, before `MCPApplicationSettings.getInstance().setEnable(true)`,
require terms acceptance (D6). Declined: the artifacts still install, the re-enable is
skipped (MCP stays off), and the dialog closes normally. The dialog's re-enable writes
the setter (no change event), so this path needs its own gate even though the live
toggle seam is gated in D6's system.

Erratum (final review, 2026-11-27): the re-enable must NOT be gated on
`getStatus(...)` of the plan's capabilities being AVAILABLE: the `ai:mcp` provider
probe reports AVAILABLE iff the MCP layer's `enable` setting is true, which is exactly
the state the re-enable step creates - a circular gate that permanently dead-ends the
MCP flow (and makes D5's terms ask unreachable). The cancelled-download risk is already
covered by the finished-event sequencing (a cancelled run emits interrupted, never
finished, so the after-install steps do not run on cancel). Gate instead on what the
run delivered: every submitted artifact must resolve local afterwards.

### D6. Terms: one persisted flag, one modern dialog, gated at the harmful moments

- Flag: new parameter `"agent-terms-accepted"` (stable string literal, persisted) on
  `AIApplicationSettings` (both gated features already gate behind the AI feature root).
  Default false. It is a plain parameter: the settings tree gives the absorbed sheet no
  entry, but the raw settings editor lists it like every other key. The owner accepted
  this as-is: the raw editor is the power-user surface and pre-accepting terms there is
  not a concern to engineer against.
- Dialog: a single helper in `org.hkijena.jipipe.desktop.commons.components.ai`
  (replacing the deleted setup dialog's package role), e.g.
  `JIPipeDesktopAgentTermsDialog.ensureAccepted(Component parent)`:
  - Returns true immediately when the flag is set (EDT callers only).
  - Otherwise builds the modern dialog: title; message carrying the consent statement
    (external AI agents and the MCP automation layer can read and modify projects and
    run operations on the user's behalf; AI models can make mistakes, so results must be
    checked); content area with a short tips list (make backups of important projects;
    monitor the agent while it works, the AI panel shows every step; JIPipe asks before
    MCP operations by default); buttons: a custom "I understand, continue" accept button
    plus Cancel (default cancelable).
  - Accept: persist the flag (`JIPipe.getSettings().saveLater()`), return true.
  - Decline or dismissal: return false, persist nothing.
- Gates (all EDT):
  1. `JIPipeDesktopProjectWorkbench.startAIChatSession(config)`: when
     `ensureAccepted` returns false, do not start the session (no panel routing, no dock
     reveal). When true (already accepted or just accepted), proceed unchanged. This
     single entry covers the agent picker, the AI store page, and future callers.
  2. `GuiCommand.onEnableSettingChanged(true)` (the live-toggle seam that serves both the
     settings sheet's "Enable MCP" checkbox and the AI monitor's enable-and-start
     confirm): when terms are unaccepted, show the dialog; declined, revert the enable
     setting to false (setter write, no layer start, save) instead of starting the layer.
     The already-confirmed "Enable and start" flow of the AI monitor then chains its own
     confirm into the terms dialog once, which is acceptable (one-time).
  3. The capability install dialog's re-enable step (D5).
- Known limitations, accepted by the owner's scoping: launch-time starts (`--mcp`,
  auto-start, enable=true at launch) never show a dialog (deliberate launches; also the
  only option while no window interaction is possible). A settings file migrated from
  another machine with enable=true and no acceptance starts the layer at launch.

### D7. Stable ids

- The embedding capability id stays the registered literal `"ai:embedding"`. Add a
  shared constant (e.g. `AIPlugin.EMBEDDING_CAPABILITY_ID = "ai:embedding"`) and use it
  wherever the literal is referenced in code that now needs it (the registry delegation
  in D1; optionally the MCP-related literals in the capability card and install dialog
  may stay as they are - they are already literals).
- The new settings parameter id `"agent-terms-accepted"` is a stable string literal
  (persisted in saved settings profiles; never code-derived).

### D8. Dev vs distro behavior (falls out, no extra code)

- Dev: no bundle present, so the bundle provider is unavailable and the artifact provider
  reports NEEDS_SETUP; the fixed install dialog downloads the published artifact through
  the run executor; afterwards the registry reports AVAILABLE and
  `hasConfiguredAndReadyEmbeddingModel()` (via D1) agrees. The search baseline stays the
  classpath database; a rebuild via the "Build AI embedding index" tool is expected after
  search-engine improvements (documented in this spec, no code).
- Verified during design review that a dev install cannot silently mismatch the baseline:
  the embedding database keys its vectors by the caller-passed model id and the baseline
  (classpath or bundle DB) loads under the CURRENT model id
  (`resolveCurrentModelId` -> `deriveModelId` -> the installed artifact's full id).
  Entry-text changes invalidate via the JEMB format version gate (CURRENT_VERSION), not
  via the model id. So the "index rebuild expected" note is about the baseline being
  older than the text improvements, not about a key mismatch.
- Distro: the bundle satisfies both the registry's bundle provider and the model start's
  bundle preference; the capability card shows "Ready" without any install; the search
  baseline is the bundle's regenerated database (up to date, no re-index). Unchanged.

## Approaches considered

- Install fix via the registry instead of the dialog (change `installOrder()` to include
  the requested capability): rejected. The contract ("requested excluded, it is the goal
  not a requirement") is pinned by javadoc and tests, and the automation layer consumes
  it; changing it there would touch more surface for no gain.
- Full unification of the two systems (modeling configured environments in the capability
  registry): rejected for now. The service gate answers a genuinely different question
  for non-default environments ("can the configured model start": local-file overrides,
  OpenAI API) that the registry does not model. The overlap is the default-model case,
  and D1 collapses exactly that overlap.
- Keeping the first-run dialog alongside the store page: rejected by the owner; the store
  page supersedes it.
- Terms on the AI store page header (earlier draft): superseded by the owner's ruling -
  terms belong to the agent/MCP moments, not to a settings-page checkbox, because the
  embedding case is harmless and the dialog is the back-off switch.
- Gating `MCPApplicationSettings.setEnable` in the setter: rejected. Parameter setters
  also run during settings load; a modal there is wrong. Gating at the live-toggle seam
  (D6 gate 2) plus the install-dialog re-enable (D5) covers every interactive on-switch.

## Constraints (house rules)

- Registered ids are stable string literals (`ai:embedding`, `agent-terms-accepted`, ...).
- No em or en dashes in code, javadoc, comments, or user-facing strings.
- Tests are headless; no Swing interaction tests. UI behavior is verified by the owner in
  the running app.
- Text-bearing UI derives sizes from measurement, never from assumed pixel values.
- Long-running work uses the run executor UI (`JIPipeDesktopRunExecuteUI`,
  `JIPipeRunnable` based runners).
- TDD: failing test first per task where a headless test is possible.

## Testing plan (headless only)

1. Plan contract for leaf capabilities: `planInstall("embedding")` (or an equivalent
   fixture registry) has exactly one row (the requested capability) and an empty
   `installOrder()`. Pins the contract the dialog fix relies on and guards against
   someone "fixing" the symptom in the registry later.
2. The D2 helper: for a leaf plan it yields exactly the requested id; for the MCP chain
   fixture it yields the install order followed by the requested id; cancelled rows are
   the dialog's concern (not visible to the helper, which takes only the plan).
3. Registry status semantics for the embedding capability are already covered by the
   existing capability tests; the D1 delegation is a one-line redirect verified by those
   probes plus the owner's eyeball round. Do not add a test that just restates the
   delegation.
4. No tests for dialog layout, dialog flow, or the terms dialog itself (Swing; owner
   verifies by eye).

## Deferred minors

Ledgered here so they are not forgotten; none block the design. Final-review
additions (2026-11-27 fix wave) are marked:

- The settings sheet's raw parameters (`port`, `auto-start`, `require-token`) render in
  the advanced sheet without the terms context; only the enable toggle is gated.
- A revoke control for the terms acceptance (e.g. a line in the MCP sheet showing the
  acceptance state with a reset button).
- The install dialog's re-enable writes the setter and therefore does not start the layer
  live (pre-existing; the layer starts at next launch or via the monitor). Unifying that
  with the parameter-write path would change layer lifecycle behavior and is out of scope.
- Shared constants for the remaining capability literals (`"ai:mcp"`, `"ai:acp-client"`,
  `"acp:agent"`) used across desktop classes.
- The artifact cache refresh on dialog open (D3) could be skipped when the cache is
  already fresh (the update run is cheap but hits the network); decide during
  implementation with the artifacts service's existing freshness handling.
- (final review, rides) `ensureAccepted` javadoc lacks an EDT-precondition one-liner; the
  trailing 4px strut after the last tip; `startAIChatSession`'s javadoc lacks a
  gate/decline sentence; the launcher decline-revert leaves the settings checkbox
  visually stale until the sheet re-renders (contract holds: nothing starts).
- (final review, rides) `onStartModel` silently no-ops for a non-project workbench
  (unreachable with current usage).
- (final review, rides) `summaryText` derives from the plan's full candidate set while
  `installRemaining` installs the selected candidate - a user switching a multi-option
  row's selection after open could see a footer claiming a download the install skips
  (single-option rows in practice).
- (final review, rides) the `ai:acp-client` card's own SERVICE row gets the
  "enabled by the re-enable step" tooltip, overstating the mechanism for that row.

## Files touched (projection)

- `jipipe-core/src/main/java/org/hkijena/jipipe/api/service/components/JIPipeAIServiceComponent.java`
  (D1: delegation; delete `isDefaultEmbeddingModelBundleAvailable()`)
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopCapabilityInstallDialog.java`
  (D2, D3, D5)
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/JIPipeDesktopAISetupDialog.java`
  (D4: delete)
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/setup/ModelConfigurationComponent.java`
  (D4: delete)
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/statusbar/JIPipeDesktopAIManager.java`
  (D4: start-model gate, deep-link retarget)
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/monitor/JIPipeDesktopAIMonitorOverviewPage.java`
  (D4: start-model gate)
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/JIPipeDesktopAgentTermsDialog.java`
  (D6: new)
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/JIPipeDesktopProjectWorkbench.java`
  (D6: session gate)
- `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/ai/AIApplicationSettings.java`
  (D6: flag; D7: constant may live here or in `AIPlugin`)
- `jipipe-launcher/src/main/java/org/hkijena/jipipe/launcher/commands/GuiCommand.java`
  (D6: gate in `onEnableSettingChanged`)
- `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/ai/AIPlugin.java`
  (D7: capability id constant)
- Tests: `JIPipeCapabilityRequirementPlanTest` (extend) and a new test for the D2 helper.

## Left to the builder

- Exact wording of the consent statement and the tips (owner reviews in the eyeball
  round; keep each tip to one line, honest, no marketing tone).
- Where the disabled-row reason renders (tooltip vs muted note), subject to the
  measurement rule.
- The revert mechanism details in D6 gate 2 (setter write vs parameter write with
  re-entrancy care), as long as declined means: enable stays false, nothing starts.
- The updated-event subscription lifecycle in the dialog (subscribe on open, unsubscribe
  on close or dispose).
