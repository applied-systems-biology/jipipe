# AI capability and terms unification Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the capability registry the single authority for default-embedding availability, fix the capability install dialog's dead Install, replace the first-run AI setup dialog with settings-page deep links, and gate agent sessions and MCP enablement behind a persisted terms dialog.

**Architecture:** The registry's OR-combined providers (installed artifact or verified bundle) become the authority the service gate delegates to; the install dialog collects artifacts from every present row (requirements first, requested capability last) and re-resolves after an artifact-cache refresh; a new terms dialog (modern `JIPipeDesktopDialogs.builder` system) persists one acceptance flag consumed by the agent-session entry, the install dialog's MCP re-enable, and the launcher's MCP enable seam.

**Tech Stack:** Java 21, Maven multi-module, Swing, JUnit 5 (headless), Jackson-free plain records for the capability plan.

**Spec:** `docs/superpowers/specs/2026-11-27-ai-capability-and-terms-unification-design.md`

## Global Constraints

- Registered ids are stable string literals, never code-derived: `"ai:embedding"`, `"agent-terms-accepted"`, `"enable"`, `"enable-ai"`.
- No em dashes (U+2014) or en dashes (U+2013) in code, javadoc, comments, or user-facing strings. Plain hyphen, colon, comma, or period instead.
- Tests are headless JUnit 5 in `jipipe-core/src/test/java`; no Swing interaction tests; no tests for trivial getters/setters or dialog layout. The owner verifies UI by eye.
- TDD: failing test first for every task where a headless test is possible. Tasks whose deliverable is Swing wiring verify by compile + suite + the owner's eyeball round.
- Text-bearing UI derives sizes from measurement (preferred sizes, FontMetrics); no assumed pixel sizes for anything enclosing text.
- Long-running work stays on the run executor UI (`JIPipeDesktopRunExecuteUI.runInDialog`, `JIPipeRunnable` runners).
- Verification commands: `mvn compile -pl jipipe-core` for compile checks; `mvn test -pl jipipe-core -Dtest=<Class>` for targeted tests; full `mvn test -pl jipipe-core` once at the end. Do not kill processes.
- Commit message prefix: `feat(#1376): ...` / `fix(#1376): ...` matching the branch's history.
- Phantom `NoSuchMethodError` gotcha: if a stale compiled class shadows a change, delete the affected `jipipe-core/target` subpackage and rerun.

## Review Focus

The five inputs most likely to bite a real user, with the test or eyeball owner:

1. **Offline at start** (artifact cache empty because the startup remote fetch failed): opening the install dialog must refresh the cache and re-resolve the row buttons; a row that still cannot resolve must state why instead of being silently dead. Eyeball owner: Task 3's wiring (no headless test possible).
2. **Distro install (bundle present, capability already AVAILABLE)**: the dialog must say "Nothing to install" and never offer a dead install. Test: `availableCapabilityYieldsEmptyPlan` in Task 2.
3. **Existing MCP user** (enable=true persisted from before the terms system, acceptance unset): the next manual off-to-on flip asks terms once; declining leaves MCP off and starts nothing. Eyeball owner: Task 5.
4. **Cancelled row then "Install & Re-enable"**: cancelled rows contribute nothing; the dialog closes cleanly with no error. Eyeball owner: Task 3 (the helper is plan-pure; row cancellation is dialog state).
5. **Settings migrated across machines** (enable=true, no acceptance): launch-time starts proceed without a dialog; this is the documented limitation, not a bug to fix here. No test; behavior is pinned by Task 5 leaving launch paths untouched.

---

### Task 1: The registry becomes the default-embedding authority

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/ai/AIPlugin.java` (add constant near lines 37-43)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/service/components/JIPipeAIServiceComponent.java` (rewrite `hasConfiguredAndReadyEmbeddingModel()` around lines 299-331, delete `isDefaultEmbeddingModelBundleAvailable()`)

**Interfaces:**
- Consumes: `JIPipe.getCapabilities().getStatus(String)` returning `JIPipeCapabilityStatus` (existing).
- Produces: `AIPlugin.EMBEDDING_CAPABILITY_ID` (public static final String, value `"ai:embedding"`), used by Task 1's delegation. Later tasks may reference it.

- [ ] **Step 1: Add the capability id constant to `AIPlugin`**

Below `DEFAULT_EMBEDDING_ARTIFACT`:

```java
/**
 * The capability id of the default embedding model (registered by
 * StandardSettingsPlugin). Stable string literal: persisted in the
 * capability registry and referenced by the service gate.
 */
public static final String EMBEDDING_CAPABILITY_ID = "ai:embedding";
```

- [ ] **Step 2: Delegate the default-query branch to the registry**

Rewrite `hasConfiguredAndReadyEmbeddingModel()` so the default artifact query asks the registry (which OR-combines the artifact provider and the bundle provider); other queries keep the cached-local check; non-artifact environments keep `environment.isValid()`:

```java
public boolean hasConfiguredAndReadyEmbeddingModel() {
    EmbeddingApplicationSettings settings = EmbeddingApplicationSettings.getInstance();
    EmbeddingModelEnvironment environment = settings.getEmbeddingModelEnvironment();
    if (environment.isLoadFromArtifact()) {
        String query = environment.getArtifactQuery().getQuery();
        if (AIPlugin.DEFAULT_EMBEDDING_ARTIFACT.equals(query)) {
            // The registry is the authority for the default model: AVAILABLE
            // means an installed default artifact OR a verified bundle.
            return JIPipe.getCapabilities().getStatus(AIPlugin.EMBEDDING_CAPABILITY_ID)
                    .state() == JIPipeCapabilityStatus.State.AVAILABLE;
        }
        JIPipeArtifact artifact = getService().getArtifacts()
                .queryPreferredCachedArtifact(query);
        return artifact instanceof JIPipeLocalArtifact;
    } else {
        return environment.isValid();
    }
}
```

Delete `isDefaultEmbeddingModelBundleAvailable()` and any imports it leaves unused (`EmbeddingModelBundle`, `java.util.Optional`). Update the method's javadoc: the default query resolves through the capability registry (single authority), other queries unchanged.

- [ ] **Step 3: Verify compile and existing capability tests**

Run: `mvn compile -pl jipipe-core -q` then `mvn test -pl jipipe-core -Dtest='JIPipeCapability*' -q`
Expected: compile succeeds; all capability tests pass (the delegation is a redirect; the spec forbids a test that restates it).

- [ ] **Step 4: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/plugins/ai/AIPlugin.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/api/service/components/JIPipeAIServiceComponent.java
git commit -m "feat(#1376): the capability registry is the default-embedding authority"
```

---

### Task 2: Plan contract tests and the install-targets helper

**Files:**
- Modify: `jipipe-core/src/test/java/org/hkijena/jipipe/api/capabilities/JIPipeCapabilityRequirementPlanTest.java` (add two tests)
- Create: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopCapabilityInstallDialogTest.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopCapabilityInstallDialog.java` (add the static helper)

**Interfaces:**
- Consumes: `JIPipeCapabilityRequirementPlan` (record: `rows()` of `JIPipeRequirementRow(capabilityId, reason, options, preselectedProviderId)`, `installOrder()`), `JIPipeCapabilityRegistry`, `JIPipeCapabilityProvider.builder(...)`, `JIPipeProviderKind` (all existing).
- Produces: `static List<String> JIPipeDesktopCapabilityInstallDialog.installTargetIds(JIPipeCapabilityRequirementPlan plan)` - the ordered capability ids to install: `plan.installOrder()` first, then every remaining `plan.rows()` capability id, deduplicated, insertion order kept. Task 3 consumes this.

- [ ] **Step 1: Write the failing plan-contract tests**

Append to `JIPipeCapabilityRequirementPlanTest`:

```java
@Test
void leafCapabilityPlanHasSingleRowAndEmptyInstallOrder() {
    JIPipeCapabilityRegistry reg = new JIPipeCapabilityRegistry();
    reg.register(new JIPipeCapability("embedding", "ai", "Embedding", "", null, List.of()));
    reg.registerProvider(JIPipeCapabilityProvider.builder(() -> JIPipeCapabilityStatus.State.UNAVAILABLE)
            .kind(JIPipeProviderKind.ARTIFACT).provides("artifact:embedding").build());
    JIPipeCapabilityRequirementPlan plan = reg.planInstall("embedding");
    assertEquals(1, plan.rows().size());
    assertEquals("embedding", plan.rows().get(0).capabilityId());
    assertTrue(plan.installOrder().isEmpty());
}

@Test
void availableCapabilityYieldsEmptyPlan() {
    JIPipeCapabilityRegistry reg = new JIPipeCapabilityRegistry();
    reg.register(new JIPipeCapability("embedding", "ai", "Embedding", "", null, List.of()));
    reg.registerProvider(JIPipeCapabilityProvider.builder(() -> JIPipeCapabilityStatus.State.AVAILABLE)
            .kind(JIPipeProviderKind.ARTIFACT).provides("artifact:embedding").build());
    assertTrue(reg.planInstall("embedding").rows().isEmpty());
}
```

- [ ] **Step 2: Write the failing helper test**

Create `JIPipeDesktopCapabilityInstallDialogTest`:

```java
package org.hkijena.jipipe.desktop.app.settings.ai;

import org.hkijena.jipipe.api.capabilities.JIPipeCapability;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityRegistry;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityRequirementPlan;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class JIPipeDesktopCapabilityInstallDialogTest {

    private static JIPipeCapabilityRequirementPlan chainPlan() {
        JIPipeCapabilityRegistry reg = new JIPipeCapabilityRegistry();
        reg.register(new JIPipeCapability("embedding", "ai", "Embedding", "", null, List.of()));
        reg.register(new JIPipeCapability("mcp", "ai", "MCP", "", null, List.of("embedding")));
        reg.register(new JIPipeCapability("acp", "ai", "ACP", "", null, List.of("mcp", "embedding")));
        return reg.planInstall("acp");
    }

    @Test
    void installTargetsOfLeafPlanContainTheRequestedCapability() {
        JIPipeCapabilityRegistry reg = new JIPipeCapabilityRegistry();
        reg.register(new JIPipeCapability("embedding", "ai", "Embedding", "", null, List.of()));
        JIPipeCapabilityRequirementPlan plan = reg.planInstall("embedding");
        assertEquals(List.of("embedding"), JIPipeDesktopCapabilityInstallDialog.installTargetIds(plan));
    }

    @Test
    void installTargetsOfChainPlanAppendTheRequestedCapabilityLast() {
        assertEquals(List.of("embedding", "mcp", "acp"),
                JIPipeDesktopCapabilityInstallDialog.installTargetIds(chainPlan()));
    }
}
```

- [ ] **Step 3: Run tests to verify they fail**

Run: `mvn test -pl jipipe-core -Dtest='JIPipeCapabilityRequirementPlanTest,JIPipeDesktopCapabilityInstallDialogTest' -q`
Expected: FAIL. The helper test fails at compile time (`installTargetIds` missing); the two plan-contract tests may already pass (they pin existing behavior) - that is acceptable, their purpose is the contract guard.

- [ ] **Step 4: Implement the helper in `JIPipeDesktopCapabilityInstallDialog`**

```java
/**
 * The ordered capability ids an install covers: the plan's install order
 * (the missing requirements, requirements first) followed by every
 * remaining row, which is the requested capability itself (excluded from
 * the install order by the registry's contract, but still installed by
 * this dialog). Deduplicated, insertion order kept.
 *
 * @param plan the requirement plan of the requested capability
 * @return the ordered capability ids to install
 */
static List<String> installTargetIds(JIPipeCapabilityRequirementPlan plan) {
    LinkedHashSet<String> ids = new LinkedHashSet<>(plan.installOrder());
    for (JIPipeCapabilityRequirementPlan.JIPipeRequirementRow row : plan.rows()) {
        ids.add(row.capabilityId());
    }
    return new ArrayList<>(ids);
}
```

Add the `LinkedHashSet`/`ArrayList` imports if missing.

- [ ] **Step 5: Run tests to verify they pass**

Run: `mvn test -pl jipipe-core -Dtest='JIPipeCapabilityRequirementPlanTest,JIPipeDesktopCapabilityInstallDialogTest' -q`
Expected: PASS (all four tests).

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/test/java/org/hkijena/jipipe/api/capabilities/JIPipeCapabilityRequirementPlanTest.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopCapabilityInstallDialogTest.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopCapabilityInstallDialog.java
git commit -m "feat(#1376): install targets cover the requested capability, plan contracts pinned"
```

---

### Task 3: Install dialog collects all rows, sequences after the run, states its reasons

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopCapabilityInstallDialog.java` (`installRemaining`, `RowController`, constructor, `dispose`)

**Interfaces:**
- Consumes: `installTargetIds(plan)` from Task 2; `JIPipe.getArtifacts().getUpdatedEventEmitter()` with `subscribe(JIPipeArtifactsServiceComponent.UpdatedEventListener)` / `unsubscribe(...)` (listener method `onArtifactsRegistryUpdated(JIPipeArtifactsServiceComponent.UpdatedEvent)`); `JIPipe.getArtifacts().enqueueUpdateCachedArtifacts()` (runs on a SwingWorker background thread, safe from the EDT); `JIPipeQueuedRunnableExecutor.getInstance().getFinishedEventEmitter().subscribeLambdaOnce((emitter, event) -> ...)` where `event.getRun()` identifies the run (the same pattern `JIPipeDesktopRunExecuteUI.runInDialog` itself uses); `SwingUtilities.invokeLater` (the finished event fires off the EDT).
- Produces: `private void afterInstallSteps(JIPipeCapabilityRequirementPlan plan)` in the dialog: the MCP re-enable (with the Task 5 terms gate) plus `setVisible(false)` plus `refreshAfterInstall()`. Task 5's step 2 only adds the gate inside this method.

**Critical fact (verified):** `JIPipeDesktopRunExecuteUI.runInDialog` is NON-blocking - it enqueues the run and returns; its dialog closes on the run's finished event. Any after-install work done inline after the call runs while the download is still running. All after-install work therefore hangs off the finished event (identity-filtered by run, like the run dialog's own subscription).

- [ ] **Step 1: Drive `installRemaining` from the helper and sequence on the finished event**

Rewrite `installRemaining(plan)`:

```java
private void installRemaining(JIPipeCapabilityRequirementPlan plan) {
    List<JIPipeRemoteArtifact> toInstall = new ArrayList<>();
    for (String capabilityId : installTargetIds(plan)) {
        RowController row = byCapabilityId(capabilityId);
        if (row == null) {
            continue; // cancelled, or not in the plan's rows
        }
        JIPipeRemoteArtifact artifact = row.remoteArtifact();
        if (artifact != null) {
            toInstall.add(artifact);
        }
    }
    if (toInstall.isEmpty()) {
        // Nothing to download (e.g. the MCP service row alone): the
        // re-enable step covers it.
        afterInstallSteps(plan);
        return;
    }
    JIPipeArtifactRepositoryApplyInstallUninstallRun run =
            new JIPipeArtifactRepositoryApplyInstallUninstallRun(toInstall, Collections.emptyList());
    // runInDialog is non-blocking: its dialog closes on the finished event, and
    // the after-install steps (re-enable, store refresh) must wait for the same
    // event, otherwise the store refresh would show the artifacts as not yet
    // installed. Subscribe first (the executor starts a queued run
    // synchronously when the queue is empty). The finished event fires off the
    // EDT; the steps touch Swing and may show a dialog, so hop to the EDT.
    JIPipeQueuedRunnableExecutor.getInstance().getFinishedEventEmitter().subscribeLambdaOnce((emitter, event) -> {
        if (event.getRun() == run) {
            SwingUtilities.invokeLater(() -> afterInstallSteps(plan));
        }
    });
    JIPipeDesktopRunExecuteUI.runInDialog(workbench, this, run);
}
```

`afterInstallSteps(plan)` (the re-enable block stays as in the current code for now; Task 5 adds the terms gate and the availability check):

```java
/**
 * The after-install steps, run once the install run has finished (or
 * immediately when nothing had to be downloaded): the MCP re-enable when
 * this dialog unlocks it, the dialog close, and the store refresh.
 */
private void afterInstallSteps(JIPipeCapabilityRequirementPlan plan) {
    if (needsMcpReenable(plan)) {
        MCPApplicationSettings.getInstance().setEnable(true);
        JIPipe.getSettings().saveLater();
    }
    setVisible(false);
    refreshAfterInstall();
}
```

Note: the finished-event sequencing is the primary protection against acting on a not-yet-installed state; Task 5 adds the availability check for the cancelled-download case (a cancelled download fires no finished event for this run's install, so the re-enable must not assume availability).

- [ ] **Step 2: Make every row's Install button state re-resolvable and honest (three states)**

`RowController` gets the button as a field and a provider resolver:

```java
/**
 * @return the artifact provider of the row's chosen candidate, or null
 *         when the choice is not an artifact provider (e.g. the MCP
 *         service row, which the re-enable step enables)
 */
JIPipeArtifactCapabilityProvider artifactProviderOrNull() {
    JIPipeCapabilityCandidate candidate = (JIPipeCapabilityCandidate) combo.getSelectedItem();
    if (candidate == null) {
        return null;
    }
    JIPipeCapabilityProvider provider =
            JIPipe.getCapabilities().findProvider(candidate.providerId()).orElse(null);
    return provider instanceof JIPipeArtifactCapabilityProvider artifactProvider
            ? artifactProvider : null;
}
```

`remoteArtifact()` reuses it (query `artifactProvider.getArtifactQueryPrefix() + ":*"`, return the match iff `JIPipeRemoteArtifact`). The constructor's initial enable and the combo's action listener both call:

```java
/**
 * Re-resolves this row's Install button from the current artifact cache.
 * Three states: a remote artifact resolved (enabled), a local artifact
 * resolved (disabled, "Already installed."), or nothing in the cache
 * (disabled, reason in the tooltip: the startup repository fetch may
 * have failed; reopening the dialog refreshes). A non-artifact choice
 * (the MCP service row) is disabled with the reason that the re-enable
 * step covers it: the button never dies silently.
 */
void updateInstallButtonState() {
    JIPipeArtifactCapabilityProvider artifactProvider = artifactProviderOrNull();
    if (artifactProvider == null) {
        rowInstall.setEnabled(false);
        rowInstall.setToolTipText("No download needed: this row is enabled by the re-enable step.");
        return;
    }
    JIPipeArtifact artifact = JIPipe.getArtifacts()
            .queryPreferredCachedArtifact(artifactProvider.getArtifactQueryPrefix() + ":*");
    if (artifact instanceof JIPipeRemoteArtifact) {
        rowInstall.setEnabled(true);
        rowInstall.setToolTipText(null);
    } else if (artifact instanceof JIPipeLocalArtifact) {
        rowInstall.setEnabled(false);
        rowInstall.setToolTipText("Already installed.");
    } else {
        rowInstall.setEnabled(false);
        rowInstall.setToolTipText("The artifact information is not available. Check your internet connection and reopen this dialog.");
    }
}
```

`remoteArtifact()` becomes `JIPipeArtifact a = ...same query...; return a instanceof JIPipeRemoteArtifact r ? r : null;` (the three-state check and the install resolution must query identically).

- [ ] **Step 3: Sequence the row install on the finished event, too**

`installRow()` currently refreshes inline after `runInDialog` - the same non-blocking trap. Change it to:

```java
private void installRow() {
    JIPipeRemoteArtifact artifact = remoteArtifact();
    if (artifact == null) {
        return;
    }
    JIPipeArtifactRepositoryApplyInstallUninstallRun run =
            new JIPipeArtifactRepositoryApplyInstallUninstallRun(List.of(artifact), Collections.emptyList());
    JIPipeQueuedRunnableExecutor.getInstance().getFinishedEventEmitter().subscribeLambdaOnce((emitter, event) -> {
        if (event.getRun() == run) {
            // The artifact may now be local: re-resolve this row's button
            // (it flips to "Already installed.") and refresh the store.
            // The finished event fires off the EDT; hop before the Swing work.
            SwingUtilities.invokeLater(() -> {
                updateInstallButtonState();
                refreshAfterInstall();
            });
        }
    });
    JIPipeDesktopRunExecuteUI.runInDialog(workbench, JIPipeDesktopCapabilityInstallDialog.this, run);
}
```

- [ ] **Step 4: Subscribe to the artifact cache update and refresh once on open**

In the constructor, after `initialize(plan)`:

```java
this.artifactsUpdateListener = event -> SwingUtilities.invokeLater(this::updateRowInstallButtons);
JIPipe.getArtifacts().getUpdatedEventEmitter().subscribe(this.artifactsUpdateListener);
JIPipe.getArtifacts().enqueueUpdateCachedArtifacts();
```

Field: `private final JIPipeArtifactsServiceComponent.UpdatedEventListener artifactsUpdateListener;`. Override `dispose()` to `JIPipe.getArtifacts().getUpdatedEventEmitter().unsubscribe(this.artifactsUpdateListener)` before `super.dispose()`.

```java
private void updateRowInstallButtons() {
    for (RowController controller : rowControllers) {
        controller.updateInstallButtonState();
    }
}
```

- [ ] **Step 5: Verify compile and suite spot**

Run: `mvn compile -pl jipipe-core -q` then `mvn test -pl jipipe-core -Dtest='JIPipeDesktopCapabilityInstallDialogTest' -q`
Expected: compile succeeds; helper tests still pass. (Dialog flow is eyeball-verified by the owner: offline start, rows re-resolving after the refresh, "Already installed." after a row install, tooltips on unresolvable rows, cancelled rows contributing nothing, the store card flipping to Ready only after the download dialog finishes.)

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopCapabilityInstallDialog.java
git commit -m "fix(#1376): capability install installs the requested capability and never dies silently"
```

---

### Task 4: The terms flag and the terms dialog

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/ai/AIApplicationSettings.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/JIPipeDesktopAgentTermsDialog.java`

**Interfaces:**
- Consumes: `JIPipeDesktopDialogs.builder(parent, title)` with `message(String)`, `content(JComponent)`, `buttons(Button...)`, `show()` returning `Optional<Button>` (chosen button, empty on dismissal); `Button.custom(String, Icon)` and `Button.asDefault()`; `JIPipe.RESOURCES.getIcon16(String)`; `AIApplicationSettings.getInstance()`.
- Produces: `static boolean JIPipeDesktopAgentTermsDialog.ensureAccepted(Component parent)` (true when accepted now or earlier; false on decline or dismissal; persists the flag on accept), and `AIApplicationSettings.isAgentTermsAccepted()` / `setAgentTermsAccepted(boolean)` (parameter id `"agent-terms-accepted"`, default false). Task 5 consumes both.

- [ ] **Step 1: Add the persisted flag to `AIApplicationSettings`**

Field + parameter pair. The sheet has no settings-tree entry (absorbed); the flag renders only in the raw settings editor, which the owner accepted as-is (power-user surface, no pre-acceptance concern to engineer against). The flag is written by the terms dialog:

```java
private boolean agentTermsAccepted = false;

@SetJIPipeDocumentation(name = "Agent terms accepted",
        description = "Whether the agent and automation usage terms were accepted (set by the terms dialog)")
@JIPipeParameter("agent-terms-accepted")
public boolean isAgentTermsAccepted() {
    return agentTermsAccepted;
}

@JIPipeParameter("agent-terms-accepted")
public void setAgentTermsAccepted(boolean agentTermsAccepted) {
    this.agentTermsAccepted = agentTermsAccepted;
}
```

- [ ] **Step 2: Create the terms dialog helper**

`JIPipeDesktopAgentTermsDialog` (utility class, private constructor):

```java
public static boolean ensureAccepted(Component parent) {
    if (AIApplicationSettings.getInstance().isAgentTermsAccepted()) {
        return true;
    }
    Button accept = Button.custom("I understand, continue",
            JIPipe.RESOURCES.getIcon16("actions/check.png")).asDefault();
    Optional<Button> choice = JIPipeDesktopDialogs.builder(parent, "AI agents and automation")
            .message("External AI agents and the MCP automation layer can read and modify your "
                    + "projects and run operations on your behalf. AI models can make mistakes: "
                    + "carefully check what they suggest before you rely on their results.")
            .content(tipsPanel())
            .buttons(accept)
            .show();
    if (choice.filter(button -> button == accept).isEmpty()) {
        return false;
    }
    AIApplicationSettings.getInstance().setAgentTermsAccepted(true);
    JIPipe.getSettings().saveLater();
    return true;
}
```

`tipsPanel()` builds a vertical `Box` of one-line `JLabel`s (left-aligned, small icon or dash prefix, no fixed sizes: labels lay out from their measured preferred size). The exact tips:

- "Make regular backups of important projects."
- "Monitor what the agent does: the AI panel shows every step."
- "JIPipe asks before MCP operations run by default; you can tighten or allow them in the MCP settings."

Keep the identity comparison (`button == accept`) exactly: the chrome records the button instance, as in `JIPipeDesktopAIMonitorMCPPage.startMcp()`.

- [ ] **Step 3: Verify compile and suite spot**

Run: `mvn compile -pl jipipe-core -q` then `mvn test -pl jipipe-core -Dtest='JIPipeCapabilityRequirementPlanTest' -q`
Expected: compile succeeds; suite spot passes. (Dialog wording and layout are eyeball-verified by the owner; the flag pair is a trivial getter/setter, deliberately untested.)

- [ ] **Step 4: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/plugins/ai/AIApplicationSettings.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/JIPipeDesktopAgentTermsDialog.java
git commit -m "feat(#1376): persisted agent terms with a modern consent dialog"
```

---

### Task 5: The three terms gates

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/JIPipeDesktopProjectWorkbench.java` (`startAIChatSession`, around line 891)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopCapabilityInstallDialog.java` (`installRemaining` re-enable block)
- Modify: `jipipe-launcher/src/main/java/org/hkijena/jipipe/launcher/commands/GuiCommand.java` (`onEnableSettingChanged`, around line 358)

**Interfaces:**
- Consumes: `JIPipeDesktopAgentTermsDialog.ensureAccepted(Component)` from Task 4.
- Produces: nothing consumed by later tasks.

- [ ] **Step 1: Gate the agent session entry**

`startAIChatSession(AcpLaunchConfig config)` becomes:

```java
public void startAIChatSession(AcpLaunchConfig config) {
    // The terms are the back-off switch for agent sessions: asked once,
    // persisted; declining aborts the session before anything starts.
    if (!JIPipeDesktopAgentTermsDialog.ensureAccepted(getWindow())) {
        return;
    }
    JIPipeDesktopAIAssistantPanel panel = routeToAIAssistantPanel();
    if (panel != null) {
        panel.startNewSession(config);
    }
}
```

(`getWindow()` exists on the workbench; the gate sits before any panel routing or dock reveal. This single entry covers the agent picker and the AI store page.)

- [ ] **Step 2: Gate the install dialog's MCP re-enable**

In `afterInstallSteps` (added by Task 3; it runs when the install run has finished), replace the re-enable block (the artifacts installed; a decline or a not-available plan skips only the re-enable):

```java
if (needsMcpReenable(plan)) {
    // A cancelled download must not unlock MCP: the re-enable only when
    // every capability the plan covered is actually available now.
    boolean allAvailable = installTargetIds(plan).stream()
            .allMatch(id -> JIPipe.getCapabilities().getStatus(id)
                    .state() == JIPipeCapabilityStatus.State.AVAILABLE);
    if (allAvailable
            && JIPipeDesktopAgentTermsDialog.ensureAccepted(this)) {
        MCPApplicationSettings.getInstance().setEnable(true);
        JIPipe.getSettings().saveLater();
    }
}
```

The terms ask happens once, from the finished event (the dialog is still open at that point; a declined ask closes the dialog without re-enabling). Import `JIPipeCapabilityStatus` if missing.

- [ ] **Step 3: Gate the launcher's MCP enable seam**

`onEnableSettingChanged` in `GuiCommand` (the seam serving the settings sheet's "Enable MCP" checkbox and the AI monitor's enable-and-start confirm; runs on the EDT):

```java
private static void onEnableSettingChanged(boolean enabled) {
    if (enabled) {
        if (!JIPipeDesktopAgentTermsDialog.ensureAccepted(null)) {
            // Declined: revert without starting the layer. The setter write
            // fires no change event, so this cannot recurse into this method.
            MCPApplicationSettings settings = MCPApplicationSettings.getInstance();
            if (settings != null) {
                settings.setEnable(false);
                JIPipe.getSettings().saveLater();
            }
            return;
        }
        startMcpFromHooks();
    } else {
        stopMcpFromHooks();
    }
}
```

Launch-time paths (`--mcp`, auto-start, enable at launch) stay untouched: they never reach this method (documented limitation in the spec).

- [ ] **Step 4: Verify compile of both modules and the suite spot**

Run: `mvn compile -pl jipipe-core,jipipe-launcher -q` then `mvn test -pl jipipe-core -Dtest='JIPipeCapability*' -q`
Expected: both compile; tests pass. (Gate flows are eyeball-verified: picker and store session start ask once; the settings checkbox and the monitor's enable-and-start chain into the dialog; decline reverts.)

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/JIPipeDesktopProjectWorkbench.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopCapabilityInstallDialog.java \
  jipipe-launcher/src/main/java/org/hkijena/jipipe/launcher/commands/GuiCommand.java
git commit -m "feat(#1376): agent sessions and MCP enablement require the agent terms"
```

---

### Task 6: Remove the first-run dialog, deep-link the AI store page

**Files:**
- Delete: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/JIPipeDesktopAISetupDialog.java`
- Delete: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/setup/ModelConfigurationComponent.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/statusbar/JIPipeDesktopAIManager.java` (`startEmbeddingModel`, `openAISettingsSection`, imports)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/monitor/JIPipeDesktopAIMonitorOverviewPage.java` (`onStartModel`, imports)

**Interfaces:**
- Consumes: `hasConfiguredAndReadyEmbeddingModel()` (Task 1 semantics); `JIPipeDesktopAIStoreApplicationSettings.ID` (existing store page id, already the deep-link target the capability cards use); `JIPipeDesktopProjectWorkbench.openSettingsSection(SettingsScope.APPLICATION, String)`.
- Produces: nothing.

- [ ] **Step 1: Retarget the AI manager's start and configure actions**

`startEmbeddingModel()` (no dialog, no terms; deep-link when the model is not ready):

```java
private void startEmbeddingModel() {
    JIPipeAIServiceComponent aiService = JIPipe.getInstance().getAiService();
    if (!aiService.hasConfiguredAndReadyEmbeddingModel()) {
        openAIStoreSettingsSection();
        return;
    }
    aiService.tryStartEmbeddingModel();
}
```

Add `openAIStoreSettingsSection()` deep-linking
`openSettingsSection(SettingsScope.APPLICATION, JIPipeDesktopAIStoreApplicationSettings.ID)` and retarget the existing `openAISettingsSection()` (currently the absorbed id `AIApplicationSettings.ID`, which is no longer a legal deep-link target) to the same store page id. Remove the deleted dialog's import.

- [ ] **Step 2: Retarget the AI monitor's start action**

`onStartModel()` in the overview page:

```java
private void onStartModel() {
    JIPipeAIServiceComponent aiService = JIPipe.getInstance().getAiService();
    if (!aiService.hasConfiguredAndReadyEmbeddingModel()) {
        if (getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench projectWorkbench) {
            projectWorkbench.openSettingsSection(SettingsScope.APPLICATION,
                    JIPipeDesktopAIStoreApplicationSettings.ID);
        }
        return;
    }
    JIPipe.getInstance().getAiService().tryStartEmbeddingModel();
}
```

Remove the deleted dialog's import.

- [ ] **Step 3: Delete the dialog and its model config component**

```bash
git rm jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/JIPipeDesktopAISetupDialog.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/setup/ModelConfigurationComponent.java
```

- [ ] **Step 4: Verify no references remain, compile, run the full suite**

Run: `grep -rn "JIPipeDesktopAISetupDialog\|ModelConfigurationComponent" jipipe-core/src/main jipipe-launcher/src/main --include="*.java"`
Expected: no matches.

Run: `mvn compile -pl jipipe-core,jipipe-launcher -q` then `mvn test -pl jipipe-core -q`
Expected: compile succeeds; the full jipipe-core suite is green (baseline 2165 tests, 0 failures, 6 skips; new tests from Task 2 raise the count).

- [ ] **Step 5: Commit**

```bash
git add -A jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/statusbar/JIPipeDesktopAIManager.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/monitor/JIPipeDesktopAIMonitorOverviewPage.java
git commit -m "feat(#1376): the AI store settings page replaces the first-run AI setup dialog"
```
