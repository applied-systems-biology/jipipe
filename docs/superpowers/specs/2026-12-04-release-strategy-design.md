# Release Strategy Redesign - Reconciled Design

**Work item:** [#1348](https://asb-git.hki-jena.de/RGerst/jipipe/-/work_items/1348) "Release strategy redesign"
**Status:** Draft for maintainer approval (2026-12-04). Not yet approved; nothing on GitLab has been changed.
**Supersedes:** `docs/superpowers/specs/2026-11-16-release-strategy-design.md` (branch `1348-release-strategy-design`, MR !203), which is outdated and must not be merged as-is.
**Base document:** `JIPipe-release-management-implementation-brief-consolidated.md` (maintainer-provided). This doc adopts that brief as the architecture and records the repo-specific reconciliation, the maintainer's overrides, and the verified facts. Where this doc and the brief disagree, this doc wins because it reflects the maintainer's explicit decisions; where this doc is silent, the brief applies.

## 1. What changed since the 2026-11-16 spec

The 2026-11-16 spec is superseded for these reasons:

| Old spec | Now |
| --- | --- |
| Channel marker `v` in package names (`JIPipe-6.0.131v-...`) | Removed. Both tracks publish plain `MAJOR.MINOR.CI_PIPELINE_IID` versions. The channel is expressed by display mode, release type (GitHub prerelease vs release) and launcher product, not by a filename marker. |
| `z` = IID of the producing MR, extracted by a `version.sh` walk-back parse of merge commits | `z` = `CI_PIPELINE_IID` of the publication pipeline. No git walk-back exists at all; version resolution is `pom x.y` + pipeline IID. |
| Pi decides the bump at milestone close and opens a bump MR on master | Retained and made a hard maintainer requirement (section 3). |
| Stable gets the milestone state via direct publication pipeline | Stable receives selected first-parent integration units through **generated promotion MRs** (brief sections 5 and 6). |
| Launcher passes `--display-mode` with `v`-marked splash versions | Display modes retained; splash shows the plain stamped version. |

Factual errors in the old spec that no longer matter but are recorded for the record: "5 of the last 30 merge commits have no MR IID" (checked 2026-12-04: 0 of the last 60 lack one) and "17 literal title sites" (43 `JIPipe...` string literals exist in jipipe-core today, of which some are file-system paths, not titles; see section 6).

## 2. Verified repository facts (2026-12-04)

- GitLab project `RGerst/jipipe`, ID 131, default branch `master`, public. Only tags: `v5.3.0`, `1.59.1`. No `stable` branch, no 6.0.0 tag, no 6.0.0 release exists yet.
- Instance version API requires authentication; all CE capability checks in the brief were verified against current docs instead. Pull mirroring is Premium-only and is not needed by this design.
- Flow is MR-based with normal merge commits (236 of the last 300 first-parent commits are merges; !240 integrated 85 commits). No squash policy is configured. The merge method stays unchanged (brief section 6.2).
- Labels are the legacy set only; no `semver::*` or `release::*` labels exist yet. Exactly one milestone ("Release strategy redesign", id 20 / iid 9) is attached to #1348; the other active milestones (AI, Interactive JIPipe, Data management overhaul) are roadmap feature lines, consistent with "milestone = feature line, not version".
- `#1371` (statistics kill switch) is merged; `.gitlab-ci.yml` already sets `JIPIPE_DISABLE_STATISTICS=1` globally.
- CI publishes master snapshots today: `distribution_package` clones `jipipe-distribution-files` (~2.8 GB LFS payload) and runs `step1/2/3`, producing `snapshot<IID>` archives; `upload_to_package_registry`, `upload_to_github_prerelease` (idempotent delete-and-recreate), `sync_github_repo` (GitHub mirror), `docker_build_push` (`:latest`).
- Version sources: root `pom.xml` at `6.0.0-SNAPSHOT` with ~20 child POMs on the same version; `VersionUtils.FALLBACK_VERSION = "6.0.0"`; `VersionUtils.getJIPipeVersion()` reads `CorePlugin`'s manifest `Implementation-Version` and strips everything after `-`, so every dev/CI build reports `6.0.0`. `PathUtils.getJIPipeUserDir()` keys the profile directory on that version, so all builds currently share the `6.0.0` profile.
- Window-title literals: 43 `JIPipe...` string literals in jipipe-core. They split into actual window titles (`JIPipeDesktopProjectWindow.updateTitle`, run-next window, theme editor/manager, data tracer, backups, support assistant, notifications, capability install dialog, artifacts/plugins manager frames, splash name) and non-title literals that must not be touched by a blind sweep (artifacts directory names in `JIPipeArtifactsServiceComponent`, ACP client info, RO-Crate keywords, temp directory prefixes).
- `jipipe-launcher` (Rust, project 260) currently asks the CMS for `/api/snapshots/latest`, installs whatever it returns, and auto-updates after a short delay. `jipipe-cms-website` (Spring, project 332) serves `/api/snapshots/latest` from GitHub prereleases with GitLab generic packages as mirror, and `/api/releases/latest` from static Squidex CMS content (5.3.0 era). Launcher and CMS work items #5 and #7 exist for the channel split.
- `jipipe-distribution-files` holds the packaging templates, an embedded JDK (345 MB) and the Maven dependency payload (2.8 GB with LFS); #1374 moves the templates out of repository tracking entirely - the platform bundles are published to the GitLab generic package registry (version + sha256, explicit publish step) because the GitHub mirror would otherwise burn its 500 MB/month free LFS quota on every snapshot, and the text config becomes a committed file under `dist/templates/jaunch/config/` - and drops the JDK and Maven payload (#1363 decoupling).

## 3. Versioning policy (authoritative)

This section is the maintainer's explicit decision and overrides brief section 7 where they differ.

### 3.1 The scheme

Both tracks publish `MAJOR.MINOR.CI_PIPELINE_IID`:

- `patch` (z) is always the `CI_PIPELINE_IID` of the publication pipeline. It is a build identifier, never a bugfix counter. It is computed at build time and injected via the build stamp; it is never committed to any POM or file.
- `major`/`minor` (x.y) live in the POM base version and change **only** through agent-authored MRs. The maintainer never edits a POM version by hand.
- The one-time stable bootstrap release is exactly `6.0.0`.

Uniqueness property worth stating: since each publication happens in its own pipeline and IIDs are project-unique and monotonic, rolling and stable versions can never collide, including across tracks. A retry reuses its pipeline's IID and must republish identical content or stop (brief section 8).

### 3.2 How x.y changes (per-MR reconciler, maintainer decision)

The consolidated brief computes major/minor inside each publication pipeline; the first draft of this design used milestone-close bump MRs. The maintainer rejected both for master: master's version must reflect its content as each merge lands, not only at milestone close, and no human may ever edit a version. The reconciled rule:

1. **Every MR pipeline runs `version_reconcile`.** The job determines the MR's required bump (`none` / `minor` / `major`). The author may pre-declare it with a `semver::*` label (the marker); if the marker is missing, Pi on asb-llm classifies the MR diff against the merge base under the #1375 agent contract. The required base version is master's current POM x.y advanced by that bump.
2. If the MR's POM base version already equals the required value, the job passes without writing anything (fixpoint).
3. If it differs - the marker is missing and no bump commit exists yet, or master moved ahead since the last run - the job commits the correction onto the MR branch (POM base version lines only, authored by the release bot), pushes it, and exits non-zero with "version reconciled, rerunning". The push retriggers the MR pipeline; the next run reaches the fixpoint and passes. Convergence is bounded because the job pushes only when the derived value differs and its commits touch version lines only.
4. **Merge enforcement is native: semi-linear history.** The project merge method becomes "Merge commit with semi-linear history" (API `merge_method: rebase_merge`; Free tier, Self-Managed included). Merge commits are still created - first-parent units and `cherry-pick -m 1` keep working - but a merge is only accepted when the source branch contains the current target head, so a stale branch can never merge even when its POM change would apply cleanly. When master moves, the branch is updated (UI rebase, or a master merge into the branch); the push reruns the pipeline and the reconciler re-derives against the new master, so a major MR always wins over an already-merged minor and a merged requirement can never be lowered. The same setting protects promotion MRs: a promotion branch is by construction built from the current stable head, and if stable moved meanwhile the merge is refused. Git also resolves the degenerate case correctly on its own (verified: two branches deriving the same version change the same POM line identically and merge cleanly without a double bump).
5. **Settings that close the CI-bypass paths** (instance state verified via API on 2026-12-04):
   - "Enable automatic rebase prior to merge" stays **off**: it rebases at merge time without rerunning CI, so an untested reconciliation could land. (UI checkbox next to the merge method; not exposed via the projects API.)
   - "Pipelines must succeed" is already on and "Skipped pipelines are considered successful" is already off; this also disables the "Rebase without pipeline" option, the second CI-free mutation path.
   - Squash configuration unchanged (verified `default_off`); the merge method is the only setting left to change - `merge_method` is still `merge` as of 2026-12-04 and must become `rebase_merge` (semi-linear).
   - Direct pushes to master are **No one** (applied on the instance 2026-12-04): every change flows through an MR, so nothing bypasses `mr_gate` and `version_reconcile`. The 64 direct pushes of the last 300 first-parent commits would now be one-commit MRs.
6. **Stable stays independent.** The promotion MR carries the stable-side classification into stable's POM base version (controller commit, reviewed like any MR), because master's x.y can legitimately be ahead of stable's. The controller re-verifies at promotion time that master's x.y is greater than or equal to stable's (the old spec's ordering invariant, retained as a check).

Consequences for the existing items:

- #1375's milestone-close bump MR on master is replaced by the per-MR reconciler. #1375 keeps the agent contract (strict schema, dry-run reproducibility gate, persisted decisions) and now serves: per-MR classification, the stable-side classification inside the promotion MR, and release notes. Milestone close still triggers the promotion; it no longer touches master's version.
- The reconciler's credential needs care: protected variables are not available to MR pipelines (they run on `refs/merge-requests/*`). Primary: an unprotected masked project access token with the Developer role - it can push only to unprotected branches and, being a normal push identity, its pushes retrigger the pipeline. `CI_JOB_TOKEN` push is demoted: the docs state job-token pushes do not trigger new pipelines, which would stall the reconciler loop unless a pipeline were triggered separately. A scheduled sweeper running on master (which does receive protected variables) remains the fallback that avoids MR-pipeline secrets entirely at the cost of latency.
- Bot commits are strictly limited to POM version lines; any other diff in a bot commit is a bug and must fail the job. The promotion controller recognizes version-only units (path-filtered) and excludes them from stable cherry-picks; the promotion MR normalizes stable's POM itself.
- #1372's build stamp is the only place z exists. `JIPipeBuildInfo` (`version`, `channel`) is generated by Maven resource filtering from `-Djipipe.build.version` / `-Djipipe.build.channel`; no stamp means `dev`.
- The `version.sh` walk-back machinery from the old spec is deleted from the design entirely.

### 3.3 Application identity and display modes

Unchanged from #1372 except that no `v` marker exists:

| Mode | Window title | Splash / About |
| --- | --- | --- |
| `stable` | `JIPipe` | `JIPipe 6.1.2404` |
| `volvox` | `JIPipe 6.1` | `JIPipe 6.1.2402` |
| `explicit` | `JIPipe 6.1.2404` | full version |
| `dev` | `JIPipe dev` | `JIPipe dev` |

Profile directories (from #1372 section 5, still required because z changes per build): volvox and the stable launcher key on `x.y`; explicit installs key on `x.y.z`; dev keys on `dev`. Carry-over from existing `6.0.0` profiles must keep working; today every build shares the `6.0.0` profile directory because `getJIPipeVersion()` strips `-SNAPSHOT`.

Scope note for the title unification (corrects #1372's "17 sites"): the sweep converts window titles only. The 2026-12-04 audit found 43 `JIPipe...` literals; `JIPipeArtifactsServiceComponent`'s `JIPipe` strings are directory names, `AcpConnection` uses `JIPipe` as client info, `JIPipeProjectCrate` uses it as RO-Crate keyword, and `PathUtils`/`JIPipe` use it for temp-directory prefixes. These are not titles and must not be converted.

## 4. Stable promotion (adopted from the brief, with repo notes)

Adopted wholesale from brief sections 4 to 6: first-parent integration units (`git cherry-pick -x [-m 1]`), atomic coupling via union-find over multi-milestone units, declared `depends_on_milestones` in a fenced YAML block, immutable plans, local preparation as the dry run, generated promotion MRs with secret-free validation pipelines, controlled merge with source-SHA guard plus post-merge tree-equality check, and the `.releases/promotions/` integration ledger on stable.

Repo-specific notes:

- The controller lives in this repository under `release/` and runs in ordinary pipelines. Trust model: all current merge work is authored/merged by the maintainer, which matches the brief's section 9 escape clause ("if all relevant developers are trusted release administrators"). Stable's protected branch allows merges to Maintainers only; the controller-mediated merge is the operational norm, and the stable publication job independently verifies the merge receipt and tree equality. Splitting the controller into a separate release-management project remains the documented upgrade path if the team grows.
- Protected CI variables are not exposed to MR pipelines (they run on `refs/merge-requests/*`, not a protected ref), so promotion-MR validation jobs are secret-free by construction. Publication credentials exist only in the stable-branch pipeline. This is the security boundary; it needs no extra infrastructure.
- The `validate_promotion` job rule from the brief (trigger on `merge_request_event` with target `stable`) slots into the existing `.gitlab-ci.yml` stage list; the project-wide "Pipelines must succeed" merge check is proposed but must be evaluated against normal master MRs before enabling (it is project-wide).
- The MR gate from #1373 (fail MRs whose linked work items have no milestone or a closed one) is unchanged and satisfies #1348's "dangers" list.
- Mixed-milestone units couple milestones (brief section 4.3); the acceptance-test list in brief section 12 covers the transitive cases.

## 5. Rolling publication

- A successful master publication pipeline stamps `x.y` (from the POM base version) + its own IID, builds via `dist/build-distribution.sh` once #1374 lands (until then via the current distribution-files flow), and publishes as today's jobs do, with `snapshot<IID>` naming replaced by the real version.
- An ordering guard is added so an older master pipeline cannot overwrite a newer rolling publication (compare the currently published build identifier before upload; `resource_group` serialization for the publication jobs).
- GitHub prereleases keep their idempotent delete-and-recreate behavior, now keyed on `6.x.y<IID>` instead of `<version>-snapshot<IID>`. Docker `:latest` moves to the stable channel; `:volvox` becomes the rolling tag.
- No GitLab Release is created per master build; the existing GitHub prerelease + generic package registry provide traceability (brief section 8 allows this).

## 6. Work item reconciliation

| Item | Action |
| --- | --- |
| #1348 | Update the "Semver" section to the section 3 policy (agent MRs change x.y, z = pipeline IID, 6.0.0 bootstrap exception) and remove the "v" marker naming. Draft text is in the plan file. |
| #1372 (M1 identity) | Re-scope: display-mode table without `v`; title sweep limited to real window titles (43 literals audited, path/product literals excluded); build stamp as in the item; profile keying unchanged. |
| #1373 (M2 CI) | Re-scope: drop `version.sh` walk-back (version = POM x.y + pipeline IID); keep `mr_gate` (milestone required on the MR or on a linked work item, and open - the OR rule is mandatory because in-flight lines like #1332/#1419 carry no milestone), add the `version_reconcile` job, rolling ordering guard, `validate_promotion` rule, `release_stable` job with merge-receipt check; delete `snapshot<IID>` naming after #1374. |
| #1374 (M3 dist/) | Unchanged in scope, and now **the first phase** (maintainer decision 2026-12-04): packaging moves into `dist/` while snapshots keep their current behavior. Only the pre-release change is that the build entry point takes `--version`/`--iid` instead of the marker files, so the later release work is a wiring change, not a rewrite. |
| #1375 (M7 agent) | Re-scope: the milestone-close bump MR is replaced by the per-MR `version_reconcile` job (section 3.2). The item keeps the agent contract (schema, dry-run reproducibility, persisted decisions) for per-MR classification, the stable-side classification in the promotion MR, and release notes. |
| launcher #5 | Re-scope: channel products and update dialog unchanged; version examples become `6.1.2402` (volvox) / `6.1.2404` (stable) with no `v` marker; channel endpoints as designed. |
| CMS #7 | Re-scope: channel endpoints unchanged; classifiers parse `MAJOR.MINOR.IID` without the `v` marker; stable endpoint resolves GitHub releases, volvox resolves prereleases. |
| distribution-files #1 | Unchanged (archive after #1374). |

## 7. Bootstrap checklist (all steps require explicit maintainer approval)

Sequencing (maintainer decision 2026-12-04): packaging (#1374) lands first while snapshots stay as they are, so by the time any release logic exists, everything it needs is in this repository or resolvable from the GitLab generic package registry, and the localized pipeline has been exercised by real feature-branch MRs. Policy artifacts and the read-only controller follow; CI release jobs and the bootstrap come last.

1. Approve this design and the #1348 wording update; close or redirect MR !203 (its branch holds the outdated spec).
2. Create the `release::*` / `breaking-change` / `master-only` labels and the `Release acceptance` issue template.
3. Configure the project merge settings: switch the merge method to semi-linear (`merge_method: rebase_merge`) and confirm the "Enable automatic rebase prior to merge" checkbox is off. The protections (master push and merge No one), pipelines-must-succeed, skipped-not-successful and squash settings are already in place as of 2026-12-04.
4. Protect `stable` (no direct pushes, Maintainer merges) after it is created; protect the release tag pattern.
5. Merge the #1374, #1372 and #1373 foundation MRs, then cut `stable` + tag `6.0.0` at the pinned tested revision and publish via the established procedure (brief section 3).
6. Enable the promotion flow (first real promotion after the baseline).

## 8. Risks

| Risk | Mitigation |
| --- | --- |
| Bump MR flow adds a human merge step before rolling reflects a milestone | Accepted by the maintainer: version decisions are reviewable MRs, never pipeline-internal state changes. |
| Two tracks both show `x.y.IID`; users cannot tell channels apart by number | Channel is conveyed by product name and window title (`JIPipe` vs `JIPipe Volvox`), release type (prerelease vs release) and launcher product; numbers stay globally unique. |
| Project-wide "Pipelines must succeed" may disrupt normal master MRs | Evaluate current MR pipeline behavior first; fall back to controller-verified pipeline checks before merge (brief section 6.1). |
| Role-based stable protection does not uniquely authorize the controller | Documented trust model; publication job re-verifies merge receipt and tree equality; upgrade path to a separate release project is written down. |
| The 43-literal title sweep touches data paths | Scope note in section 3.3; the sweep converts `setTitle`/window-title sites only. |
| Reconciler loops or flip-flops on nondeterministic classification | Fixpoint rule: push only when the derived value differs; bot commits touch version lines only; the marker (`semver::*` label) skips the agent call; a decision is recomputed only when the head changes or master moves. |
| MR pipeline cannot hold the push credential | Protected variables do not reach MR pipelines. Primary: Developer-role project token (normal pushes retrigger CI); CI job token push does not trigger pipelines and would stall the reconciler loop; fallback: scheduled sweeper on master. |
| Semi-linear history forces a branch update before every merge | Accepted: this is the staleness enforcement the maintainer asked for. On update the pipeline reruns and the reconciler re-derives automatically, so keeping an MR current is a rebase away. Direct pushes to master are already prohibited (applied 2026-12-04). |
