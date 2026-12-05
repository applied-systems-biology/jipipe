# Release Strategy Redesign - Implementation Plan

**Work item:** [#1348](https://asb-git.hki-jena.de/RGerst/jipipe/-/work_items/1348)
**Status:** Draft, pending design approval (`docs/superpowers/specs/2026-12-04-release-strategy-design.md`) and the maintainer's go. Nothing below has been executed.
**Authority:** `JIPipe-release-management-implementation-brief-consolidated.md` (architecture, acceptance tests) as reconciled by the 2026-12-04 design doc.

Ground rules that apply to every task:

- No production mutation without explicit approval: no `stable` branch, no 6.0.0 tag, no GitLab setting change, no live issue edit, no publication. GitLab-side edits are prepared as drafts and applied only on approval.
- Tests cover non-trivial logic only (project test policy): version arithmetic, coupling/union-find, plan immutability, classifier parsing, profile keying, ordering guards. No Swing structure tests.
- Every task verifies with `mvn -q -pl jipipe-core compile` and, where tests exist, `mvn test -pl jipipe-core` before it is called done; CI-affecting changes additionally get a feature-branch pipeline (job `feature_branch_package`) before merge.
- No em/en dashes anywhere in code or docs.

## Phase 0 - Discovery (done)

Recorded in the design doc, section 2. Includes the corrected stale claims of the 2026-11-16 spec (0 of the last 60 merge commits lack an MR reference; 43 title-area literals of which the path/product ones are excluded).

## Phase 1 - Repository-local packaging ([#1374](https://asb-git.hki-jena.de/RGerst/jipipe/-/work_items/1374))

First phase by maintainer decision (2026-12-04). Packaging moves into `dist/` while **snapshots keep working exactly as today**; no versioning, promotion or channel logic changes. End state: every file the release design needs is either in this repository or resolvable from the GitLab generic package registry, `jipipe-distribution-files` is no longer cloned by CI, and the first in-development MR exercises the localized pipeline.

Progress (2026-12-04, **merged as MR !249, merge commit `95d4aea503`**): tasks 1.1, 1.3-1.6, 1.9, 1.10 implemented. Equivalence gate passed (content level: 1005 files byte-identical, 948 archives CRC-identical, only unexplained difference was the git build metadata in 58 reactor jars). All nine input bundles published to the registry as `2026.12.04`; the first CI fetch run failed because one upload (plugin-dependencies) was silently swallowed by a sign-in redirect (curl --fail treats 3xx as success) - fixed in `655f0de753` (redirect-following + sha256 re-download verification), re-published and verified. First master run through the new path (job 12441) failed in the Maven test gate, not the packaging: `ImportDataTableArchiveTest` could not clean its @TempDir on runner nodeASB01 (docker-data on NFS; the test JVM provably holds no fixture files open - local fd-sampled run; same tree green on Asterios/Atlas). The automatic retry (job 12446) succeeded on the same runner - one-off NFS client cache race, absorbed by the existing `retry: 1`. Follow-ups: ~~remove the temporary `feature_branch_package_legacy` job~~ (done, `c401606160`), and optionally bind-mount local `/tmp` on the NFS-docker runners to remove the race for all runners (runner-host change, no CI change; still open, maintainer's call).

Verified starting facts (2026-12-04): templates total ~514 MB across seven platform dirs (two of them JDK8-era and obsolete: `linux64-jdk8`, `macos-jdk8`, `win64-jdk8`); the jaunch config is LFS-tracked in the old repo and defines the product name (`program-name = 'JIPipe'`) but no version; `dist/` already holds `dist-info.json`, the generator, `zip/`, `docker/`, `nsis/`, `easyinstall-env/` (54 MB); the current generated `dist/zip/*.sh` use `-SNAPSHOT` jar fallbacks and hardcode `JIPipe_VERSION="Development"`; CI keeps an explicit go-offline workaround for the vanished `bsh 2.1.0` referenced by the remote `6.0.0-SNAPSHOT` POMs. Template binaries are deliberately **not** tracked in this repo (LFS or direct): the GitHub mirror would push all LFS objects on every tag, and GitHub's free LFS quota is 500 MB/month, so snapshots would burn it; the bundles live in the GitLab generic package registry instead, resolved by version with sha256 sidecars.

| # | Task | Notes |
| --- | --- | --- |
| 1.1 | Define the `dist/` target layout and the include/exclude decision for each template dir | keep `linux-x64`, `win-x64`, `macos-arm64`, `macos-x64`, `nsis`, `jaunch`; drop the three `*-jdk8` dirs (#1363 removes Fiji/JDK8 anyway); the jaunch config becomes a plain committed file under `dist/templates/jaunch/config/` |
| 1.2 | Template binaries are **not** tracked in this repository: publish each template bundle as a versioned asset in the GitLab generic package registry (`dist/templates/<name>/<version>/<name>.tar.zst`, one bundle per platform dir plus `jaunch`), and have `build-distribution.sh` or the CI job download the latest published version (`--template-version <v>` to pin) with a sha256 sidecar. Rationale: the GitHub mirror (`sync_github_repo` pushes every tag and all LFS objects) makes any LFS here count against GitHub's free 500 MB/month bandwidth on every snapshot download, and CI clones of this repo stay small. The jaunch config file currently LFS-tracked in the old repo gets committed as a plain file in `dist/templates/jaunch/config/` (it is text, 15 KB). Publishing a new bundle version is an explicit `dist/publish-templates.sh` step, never automatic | affects clone time for every developer; content addressed by version + sha256 so a build is reproducible by pinning. Verified 2026-12-04: anonymous reads of this public project's generic packages work (probe: HTTP 200 on an existing snapshot package file), so local builds need no token; CI uses `CI_JOB_TOKEN`. Publishing needs `DIST_INPUTS_TOKEN` (`api` scope) |
| 1.3 | Single entry point `dist/build-distribution.sh --version <v> --iid <n> --platform <p>\|all [--output <dir>]` replacing `step1/2/3` and the six marker files | same outputs as today: plugins zip, Linux tar.gz, Windows zip, Windows NSIS installer, macOS app zip; snapshot naming preserved for now (`<version>-snapshot<iid>`) so the existing CI steps need only a path change |
| 1.4 | Port the step scripts into the entry point as ordered phases (prepare source tree -> generate zip targets -> build platform packages), keeping the NSIS/macOS/AppImage logic byte-for-byte where possible | the `initial-scijava/jipipe-dev` + `git archive` dance is replaced by the script running in the CI checkout; verify the embedding-model-bundle phase (`git lfs pull --include="scripts/embedding-model-bundle/**"`) moves into the same phase boundary |
| 1.5 | Update `dist/generate-dist-scripts.py` and `dist-info.json`: drop the `-SNAPSHOT` jar fallbacks (one artifact name per module), keep `repo1.maven.org` URLs for now, optionally add the `jipipe.hki-jena.de/mvn` fallback where an artifact exists there | Maven-mirror switch stays a separate follow-up (design: reduce dependence on maven.imagej.net); do not combine |
| 1.6 | Rework `distribution_package` and `feature_branch_package` in `.gitlab-ci.yml` to call the new entry point from the checkout, downloading the pinned template bundles from the generic registry (using `CI_JOB_TOKEN`, which can read the project's own generic packages), and stop cloning `jipipe-distribution-files` | keep job names and artifact paths identical so `upload_to_package_registry`, `upload_to_github_prerelease`, `docker_build_push` and `sync_github_repo` are untouched |
| 1.7 | Equivalence gate: run the old and new pipelines on the same commit(s) and compare the produced artifact sets (names, sizes, sha256 where content should match; contents differ only in build timestamps if at all) | this is the acceptance evidence for the MR; include the plugins zip as the primary object and the Linux tar.gz as the platform sample |
| 1.8 | Publish the initial template bundles: one-time `dist/publish-templates.sh` run from the current `jipipe-distribution-files` checkout (before its archive), uploading each bundle + sha256 to the generic registry, then verify a from-scratch CI build resolves them | ordering: publishing precedes the first CI build that drops the clone; keep the old repo untouched until the equivalence gate passed |
| 1.9 | Remove the `bsh 2.1.0` go-offline workaround once the remote `6.0.0-SNAPSHOT` POMs are no longer consulted (stale deployed POMs at jipipe.hki-jena.de/mvn) | optional, tracked separately if it requires touching the deployed repo |
| 1.10 | Document the entry point and the template publishing flow in `dist/README.md`; note in #1374 that `jipipe-distribution-files` archival stays blocked until Phase 5/7 (CI references are removed here, the archive happens after the first stable release) | |

Verification: `feature_branch_package` green on the MR branch; artifact equivalence report attached to the MR; a developer machine produces the same packages from a clean checkout of this repo alone.

## Phase 2 - Policy artifacts (GitLab-only, can run alongside Phase 1)

| # | Task | Where |
| --- | --- | --- |
| 2.1 | Update #1348 "Semver" section (draft below) | GitLab |
| 2.2 | Re-scope #1372, #1373 descriptions per design doc section 6 (drafts below) | GitLab |
| 2.3 | Re-scope launcher #5 and CMS #7 (drop the `v` marker, version shape `x.y.IID`) | GitLab (other repos) |
| 2.4 | Create labels `release::testing`, `release::ready`, `release::blocked`, `release::published`, `Release blocker` (exists, name with spaces), `breaking-change`, `master-only`; note `semver::*` labels are never required (the agent decides; a marker only short-circuits it) | GitLab |
| 2.5 | Add `.gitlab/issue_templates/Release acceptance.md` (scope, evidence with rolling SHA + version, checks, maintainer readiness decision) | repo |
| 2.6 | Redirect MR !203: close it or replace its branch content with the 2026-12-04 spec | GitLab |
| 2.7 | Project merge settings - DONE as of 2026-12-04 (verified via API): merge method semi-linear (`merge_method: rebase_merge`), "Pipelines must succeed" on, "Skipped pipelines are considered successful" off, squash `never` (maintainer-tightened beyond "keep existing"; consistent with first-parent units), master "Allowed to push and merge: No one". Remaining: verify the "Enable automatic rebase prior to merge" checkbox is off in the UI (not exposed via API) | GitLab |

Progress (2026-12-04, branch `1348-release-policy-artifacts`): task 2.5 implemented as `.gitlab/issue_templates/Release acceptance.md`; the temporary `feature_branch_package_legacy` job (Phase 1 follow-up) is removed from `.gitlab-ci.yml` in the same MR. Tasks 2.1, 2.2, 2.3, 2.4, 2.6 were prepared as drafts and **applied on the maintainer's approval (2026-12-04)**: #1348 Semver section replaced; #1372, #1373, launcher #5 and CMS #7 re-scoped (CMS #7 title drops the v-marker mention); labels `release::testing`, `release::ready`, `release::blocked`, `release::published`, `breaking-change`, `master-only` plus `semver::none|minor|major` created (the semver trio is the maintainer-approved extension so the pre-declaration marker is selectable; it stays never required); MR !203 closed with a pointer to the 2026-12-04 spec. Label fact verified via API: the existing label is `Release blocker` (spaces), not `release-blocker`. Every write was verified by read-back. Phase 2 is complete except the manual UI check in 2.7 ("Enable automatic rebase prior to merge" stays off).

## Phase 3 - Deterministic core (read-only, no credentials)

Progress (2026-12-04, branch `1348-release-controller`, all seven tasks implemented with TDD): the `release/` Python module provides the GitLab API client (injectable transport, pagination, bounded retries, fail-closed), the first-parent unit enumerator (direct/merge-delta/octopus classification, baseline on-path verification, injectable MR provenance), the attribution resolver (trailers via real `git interpret-trailers`, MR milestone reconciliation, `Release-Class` validation), milestone coupling (union-find, strict fenced YAML block, cycle detection, prerequisite closure), `release status` and `release plan` (ledger replay with double-accounting refusal, revert pairing with attribution inheritance, immutable sha256-digested plans, blocked-plan reasons, CLI `python3 -m release` with exit codes 0/1/2 and `JIPIPE_RELEASE_*` env wiring), and local preparation (disposable worktree, ordered `cherry-pick -x [-m 1]`, conflict/empty abort with unit diagnostics, ledger committed last, zero remote writes). The section 12 scenario suite runs against synthetic repos with a bare remote and proved no remote mutation. Rulings: Python 3 stdlib + PyYAML + pytest (all verified locally); standalone `python:3.12-slim` CI job for the suite (the ci-base image has no Python; adding it there stays a Phase 5 decision for `validate_promotion`); mixed master-only units carrying milestones block instead of being silently excluded.

New module `release/` in this repo (Python CLI + git subprocess + minimal REST client, per the brief's default):

| # | Task | Notes |
| --- | --- | --- |
| 3.1 | GitLab API client: pagination, retry, strict error handling, read-only token support | fails closed on incomplete retrieval |
| 3.2 | First-parent unit enumerator: `git rev-list --reverse --first-parent BASELINE..SHA`, parent/mainline classification, MR provenance via `GET commits/:sha/merge_requests` + local git | |
| 3.3 | Attribution resolver: MR milestone, issue references, `Milestone-ID:`/`Release-Class:` trailers via `git interpret-trailers --parse`; fail closed on ambiguity | |
| 3.4 | Coupling: union-find over multi-milestone units; `depends_on_milestones` YAML block parser (schema-validated, safe parser only); cycle detection after collapsing atomic groups | |
| 3.5 | `release status` and `release plan`: pinned SHAs, ledger replay, selected/excluded/blocked report, immutable hashed plan JSON | read-only |
| 3.6 | Local preparation: disposable worktree at pinned stable base, `git cherry-pick -x [-m 1]`, conflict abort with unit-level diagnostics, ledger generation | no remote writes |
| 3.7 | Test suite: synthetic repos with interleaved commits, merges, squashes, reverts, multi-milestone units; mocked API fixtures; the brief's section 12 scenarios that are pure controller logic | real git fixtures, no mocks of git itself |

Milestone of this phase (the brief's "minimum useful first milestone"): `release status/plan` demonstrably selects only approved units and mutates nothing remote.

## Phase 4 - Application versioning and identity (jipipe-core)

Progress (2026-12-05, branch `1372-app-identity`, tasks 4.1-4.6 implemented with TDD): `JIPipeBuildInfo` reads the Maven-filtered `build-info.properties` (dev defaults; the only filtered resource, so no other file gets `${}` substitution); `VersionUtils.getJIPipeVersion()` prefers the stamp and falls back to the manifest; `JIPipeApplicationIdentity` renders window title, splash label and profile key per display mode (stable = plain product title, volvox = x.y title, explicit = full version, dev), defaults to stable on a stamped build and dev otherwise, with the `jipipe.display.mode` system property as CLI/test override and `--display-mode` as a SciJava `@Parameter` applied before the first profile access; `PathUtils.getJIPipeUserDir` keys on the identity profile key with carry-over that skips non-numeric directory names and never carries a newer-keyed explicit install into a launcher profile; the title sweep converts the real window titles (project window, run-next, data trace, theme editor/manager, backups, support, script external editor, capability install, plugins manager, notifications, data viewer) via `UIUtils.getWindowTitle`, leaving the path/product literals untouched. Full jipipe-core suite green (2723 tests) and the reactor compiles. The settings override test now expects the identity profile key (it pinned the old full-version keying), and identity tests reset the build stamp in `@AfterEach`.

| # | Task | Notes |
| --- | --- | --- |
| 4.1 | `JIPipeBuildInfo` reading generated `build-info.properties` (`version`, `channel`); absent resource means `dev`/`dev`; `VersionUtils.getJIPipeVersion()` prefers the stamp, manifest fallback | #1372 |
| 4.2 | Maven resource filter wiring for `-Djipipe.build.version` / `-Djipipe.build.channel` across the reactor | |
| 4.3 | `JIPipeApplicationIdentity` + `--display-mode` parsing in `JIPipeGUICommand`; defaults per #1372 | |
| 4.4 | Title sweep: real window titles only (design doc section 3.3 lists the exclusions) | #1372 |
| 4.5 | Profile keying by display mode (`x.y` volvox/stable-launcher, `x.y.z` explicit, `dev`) + carry-over from existing `6.0.0` profiles | `PathUtils` change + tests |
| 4.6 | Version comparison without channel markers becomes a non-issue (no `v` marker exists); keep `VersionUtils` comparisons as-is and pin behavior with a test | |

## Phase 5 - CI (needs the Phase 3/4 landings)

Progress (2026-12-05, branch `1373-release-ci`, tasks 5.1, 5.2, 5.4, 5.6, 5.7 implemented; 5.3 deferred by maintainer decision to a follow-up pending the labels-vs-Pi question): `build-distribution.sh` gains the `rolling` flavor - version = `x.y.CI_PIPELINE_IID` (x.y from the POM base), no marker, and the Maven build is stamped `-Djipipe.build.version=<x.y.IID> -Djipipe.build.channel=volvox` (stable releases stamp `stable`); a flat `build-version.txt` in the output dir replaces file-name parsing in every publish job. `distribution_package` builds rolling; `upload_to_package_registry` and `upload_to_github_prerelease` derive the version from `build-version.txt`, run an ordering guard (a newer published `x.y.<IID>` refuses an older pipeline's overwrite - registry query and GitHub tag list respectively), and serialize under `resource_group: jipipe-rolling-publication` (docker too). `docker_build_push` pushes `:volvox` instead of `:latest` (latest moves to the stable publication job). `mr_gate` is live and enforcing on every MR pipeline (stdlib-only `release.mrgate`; tests pin the decision logic: OR rule, open-milestone check, semver warning). It authenticates with a project access token in the masked, non-protected `GITLAB_API_TOKEN` variable, never the CI job token: the instance had historic job-token issues since GitLab's new permission system, so the project uses PATs throughout (maintainer ruling 2026-12-05; `PACKAGE_UPLOAD_TOKEN` is protected and therefore absent from MR pipelines). The first CI run exposed a real bug: `gitlab.py` appends `/api/v4` itself, but `mrgate` passed `CI_API_V4_URL`, so every request hit `/api/v4/api/v4/...` and 404'd; the client now normalizes the suffix (regression-pinned). `validate_promotion` runs `release validate-mr` on MR pipelines targeting `stable` (secret-free, `allow_failure: false`); the command validates the integration ledger fail-closed. Merge checks (5.7) were verified on 2026-12-04: pipelines-must-succeed on, skipped-not-successful off; the fallback (controller-verified pipelines before merge) stays documented in the design section 4. The maintainer added the `semver::nobump` marker (2026-12-05): a maintenance/transition case that must not bump regardless of content (release machinery, CI, policy) - for the reconciler it maps to bump `none` and suppresses reclassification; for `mr_gate` it is a regular `semver::*` marker.

| # | Task | Notes |
| --- | --- | --- |
| 5.1 | Rolling publication with stamped version: replace `snapshot<IID>` naming with `x.y.IID`; ordering guard so an older master pipeline cannot overwrite a newer rolling publication; keep idempotent prerelease recreate | |
| 5.2 | `mr_gate` job: a milestone must exist on the MR or on at least one linked work item and must be open (#1348 danger list; the OR rule is required - #1419/#1332 and the merged #1418/#1342 wave items have no milestone at all, so a work-item-only rule would fail the team's own in-flight work); warns on missing `semver::*` marker | #1373 |
| 5.3 | `version_reconcile` job (MR pipelines): marker (`semver::*` label) or Pi classification, required x.y derived from master, bot commit onto the MR branch when the POM differs, exit non-zero to retrigger, fixpoint guard; push via Developer-role project token (job-token pushes do not trigger pipelines) | design 3.2 |
| 5.4 | `validate_promotion` job (MR pipelines targeting `stable`): runs `release validate-mr`, `allow_failure: false`, no secrets | brief section 6.1 |
| 5.5 | Stable publication job: verifies merge receipt + tree equality + ledger before stamping `x.y.IID` and publishing; resource-group serialization; recovery states | brief section 8 |
| 5.6 | Docker tag split (`:volvox` rolling, `:latest` stable); GitHub mirror covers `stable` | |
| 5.7 | Confirm the project-wide merge checks stay compatible as MR pipelines grow (Pipelines must succeed and skipped-not-successful are already on, verified 2026-12-04); document the fallback if the added jobs make normal master MRs unreliable | |

## Phase 6 - Promotion MR integration

Note (2026-12-05, review M8): the Phase 3 plan JSON canonical form is deliberately thinner than brief 5.1.5 - it omits unit flags, attribution reasons, coupling/dependency evidence and readiness evidence, and discards satisfied prerequisites. When Phase 6 adds them, the digest schema gets a version bump (`schema_version: 2`) and old plans stay readable but are re-generated before use.

Execution breakdown (2026-12-05, session start; branch `1373-promotion-flow` from master unless noted):

| # | Task | Notes |
| --- | --- | --- |
| 6.0 | Docker base-image split (maintainer minor: "make the docker step run faster"): bake the apt layer into `appsysbiohkijena/jipipe-base:<hash>` rebuilt only when `dist/docker/Dockerfile.base` changes; the app image builds FROM it. Cold-run cost today: apt ~3.7 min of every publication | **separate MR `1373-docker-base-image` first** (touches dist/ + CI only); zstd payload rejected by ruling: compression time ~ offsets the 1.5 min COPY+extract gain, and the apt layer is the dominant cost |
| 6.1 | Plan canonical schema v2 (M8: unit flags, attribution reason/flags, dependency + coupling evidence, readiness evidence, satisfied prerequisites) + version-only unit exclusion (design 3.2: reconciler bot commits are path-filtered and never promoted) + `release prepare` CLI wiring + `release open-mr` (push `promotion/<digest[:12]>`, POST MR via API, description with plan digest/SHAs/milestones/readiness/validation summary; idempotent on an existing open MR for the same source branch) | old v1 plans stay readable; prepare/open-mr refuse v1 with "regenerate" |
| 6.2 | `release merge`: pre-checks (MR open + target stable + source branch matches plan; MR head pipeline success on the exact source SHA incl. a successful validate_promotion job; stable == pinned stable_base; master x.y >= stable x.y; no unfinished stable publication), sha-pinned PUT merge (no squash, source branch removal), post-merge verification (first parent == old stable tip, merged tree == validated candidate tree), merge receipt JSON | brief 6.2; refuses on any race/unauthorized state |
| 6.3 | Publication state: manifest schema + storage (GitLab Release per stable version, manifest as release asset pointing at the generic registry), ledger-vs-manifest reconciliation (feeds 6.2's unfinished-publication gate), `release publish --version` (verify + milestone closure), `release resume --version` (state report + pipeline retry), the `publish_stable` CI job on stable (verify-stable + build final stable binaries + registry/GitHub/docker `:latest` + GitLab Release + manifest; ordering guard + `resource_group: jipipe-stable-publication`; absorbs Phase 5 task 5.5), `release/runbook.md` | brief 5.4, 8, 10 |
| 6.4 | Pi adapter (#1375): strict JSON schema (`bump`: none/minor/major, reason, breaking_changes, compatibility_concerns, requires_review), fail-closed on malformed/ambiguous/unavailable, dry-run reproducibility gate (two invocations must agree), fake adapter for tests, persisted decision records; unit bump = `semver::*` label, else Pi decision, else fail closed pending recorded override; stable-side classification aggregates included units' bumps in first-parent order into the promotion commit's POM normalization; release notes formatting from the decision | design 3.2.6; master is never bumped at milestone close (version_reconcile, 5.3, stays deferred) |
| 6.5 | Disposable-project rehearsal of the full promotion on the instance (separate scratch project, no production refs) | needs a fresh PAT (the one in /home/ruman/tmp/pat.txt expired 2026-12-05) |

## Phase 7 - Bootstrap (explicit approval gate)

Exact commands from brief section 3, executed only after approval: pin the tested 6.0.0 revision, create `stable` + annotated tag in one atomic push, publish via the established procedure, record the baseline, then flip publication jobs. `jipipe-distribution-files` archive follows #1374's checklist.

## Draft: #1348 "Semver" section replacement

> ## Semver
>
> x.y.z
>
> * Both rolling and stable publish MAJOR.MINOR.CI_PIPELINE_IID. The patch component is the publication pipeline's IID (a build identifier), not a bugfix counter.
> * x and y live in the POM base version. A CI job on every MR determines the required bump (a `semver::*` label pre-declares it; otherwise the release agent classifies the MR) and, when the POM does not already match, commits the bump onto the MR branch itself, which retriggers the pipeline. Merge commits carry the reconciled version into master; conflicting bumps conflict on the POM line and re-reconcile against the advanced master. No version is ever edited by hand.
> * Rolling publications use master's current x.y plus their pipeline IID. Stable promotions carry the promoted milestone's x.y into stable's POM as part of the reviewed promotion MR. Master's x.y is therefore always ahead of or equal to stable's.
> * The initial stable release is exactly 6.0.0 as a one-time bootstrap exception.
> * The previous "v" channel marker in file names is dropped; channels are distinguished by product name, display mode, release type and launcher.

## Draft: re-scope notes for #1372 and #1373

**#1372** changes: the mode table loses the `v` marker (splash shows the plain stamped version, e.g. `6.1.2402`); the title sweep is scoped to real window titles (43 literals audited 2026-12-04; artifacts-directory, ACP client info, RO-Crate keyword and temp-prefix literals are excluded); version comparison needs no marker handling. Everything else (build stamp, display modes, profile keying, tests) stands.

**#1373** changes: `ci/scripts/version.sh` and the merge-commit walk-back are deleted (version = POM base x.y + `CI_PIPELINE_IID`, stamped by Maven resource filtering); `mr_gate`, the `version_reconcile` job (per-MR bump, design 3.2), channel-aware builds, `release_volvox`/`release_stable`, docker tag split and snapshot-name cleanup stand; add the rolling ordering guard and the `validate_promotion` rule; stable publication requires the merge receipt and tree-equality check.

## In-flight work (updated 2026-12-05)

- **Bug-fix MRs merged on purpose (maintainer clarification, 2026-12-04):** the maintainer does not want the *bugs* in 6.0.0, so the fix MRs merged first; everything that is on master is in 6.0.0. Landed 2026-12-04: !250 (feat #1419 wave D), !252 (fix #1419), !254 (fix #1436). There is no exclusion list; the Phase 7 pin is simply the tested master revision at bootstrap time (at or after the current head). !229 (plots-next) needs further work and will be handled through the new release cycle (rolling first, then promotion).
- **The #1419/#1332 line is fully merged (verified 2026-12-05)** - !248, !250, !252 landed; work items #1419, #1332, #1418, #1342 are closed. They carry no milestone, which is a promotion-time attribution question for the controller (the units predate the policy), not a `mr_gate` concern: the gate applies to new MRs only, and nothing is in flight. Do not create a retroactive milestone for them.
- **The only open MR is !229 (plots-next)** - explicitly deferred by the maintainer to the new release cycle; it gets a milestone and a semver marker when it returns. !203 (outdated spec) was closed on 2026-12-04.
- `mr_gate` therefore goes live **enforcing** (milestone on the MR or a linked item, and open); there is no in-flight work to break.

## Deferred minors

- ~~`dist/nsis/` stale 4.0.0-era copy~~ - removed in `1ce9ce7cf8` (the live installer scripts come from the templates bundle).
- ~~`fetch-inputs.sh` stages all components regardless of platform~~ - fixed in `1ce9ce7cf8` (`build-distribution.sh` passes `--components` per platform and embedding flag).
- ~~`mvn --version | head` pipefail race~~ - fixed in `1ce9ce7cf8`.
- ~~Global `.m2` CI cache block unused~~ - removed in `1ce9ce7cf8`.
- List maintained here per the deferred-minors rule; currently empty.

## Verification

- Controller: `release/` test suite (pytest) with real git fixtures; `release status` against the live project with a read-only token must produce a plan without any remote mutation (verified via GitLab audit of the test account).
- jipipe-core: `mvn test -pl jipipe-core` after each Phase 3 task.
- CI: feature-branch pipeline green (`feature_branch_package`) before each merge; Phase 5 rehearsal in a scratch GitLab project before any production approval.
