# Release recovery runbook

Operations runbook for the release controller (work item #1373, Phase 6;
brief section 10). Every recovery preserves existing users' last good
downloads and never rewrites Git history. The controller lives in
`release/`; the promotion flow is: `plan` -> `prepare` -> `open-mr` ->
(MR pipeline validates) -> `merge` -> stable pipeline publishes ->
`publish` (verify + milestone closure).

Environment: `JIPIPE_RELEASE_GITLAB_URL`, `JIPIPE_RELEASE_PROJECT_ID`,
`JIPIPE_RELEASE_GITLAB_TOKEN` (write operations). CI-side: the stable
pipeline uses `PACKAGE_UPLOAD_TOKEN` (protected), `GITLAB_API_TOKEN`
(non-protected), `GH_TOKEN`, `DOCKER_HUB_USERNAME`/`DOCKER_HUB_TOKEN`.

## Failed local picks (`release prepare`)

Symptom: `PrepareError: cherry-pick of unit <sha> failed` or an
unexpected empty pick; the worktree is discarded automatically and
stable is untouched.

1. Read the responsible unit, files and issue/MR references from the
   error. Do not skip changes or use blanket ours/theirs resolution.
2. If the conflict is a real dependency between units, declare it:
   add the prerequisite to the milestone's `depends_on_milestones` block
   and re-plan (the closure pulls both in).
3. If the change needs a stable-specific form, prepare a reviewed
   backport as its own commit with provenance and re-plan.
4. Re-run `release plan` (the plan is immutable; every change to the
   selection is a new plan with a new digest).

## Invalid or contradictory metadata

Symptom: `ReleaseError` on contradictory trailers/MR evidence,
`unknown selected milestone`, unparseable dependency blocks, or a plan
that stays blocked.

- Attribution conflicts are resolved on the source MRs (trailers or
  milestone field), never in the controller. Fix the MR metadata and
  re-plan.
- An unknown milestone id is a typo: fix the selection.
- `milestone absent from the milestone record source`: the milestone was
  closed or deleted; re-open it or fix the unit's attribution.

## Coupled milestones and readiness withdrawal

Symptom: the plan is blocked with `milestone N not ready` or coupling
reasons.

- Coupled milestones ship together (atomic groups, shared units, revert
  pairs). Either get every member ready or defer the whole group.
- If readiness is withdrawn mid-flight, the next plan run refuses; the
  in-flight promotion MR must not be merged - close it without merging
  and re-plan when ready (approvals are invalidated by regeneration).

## Units attributed to a closed milestone

Symptom: `release plan` excludes pending units with `excluded <sha>:
milestones [N] not part of this release`, and milestone N is closed.
Selecting the closed milestone does not help (`milestone absent from the
milestone record source`). The unit can never be promoted while its
attribution points at a closed milestone.

1. Re-attribute at the source: set the source MR's milestone to an open
   milestone (or fix the `Milestone-ID:` trailer for trailer-attributed
   units). Never fix attribution in the controller.
2. Re-plan; the units appear under the new milestone.
3. Prevention: before closing a milestone, check
   `python3 -m release status --baseline <sha>` (baseline: the master commit
   of the last promotion, usually `git merge-base master origin/stable`) for
   units still carrying that milestone (the `m=` column).

Incident 2026-12-13: the two #1488 pristine-workspace CI fixes (!323, !324)
were attributed to the closed "OpenCV retirement" milestone, were excluded
from every promotion, and stable kept failing `publish_docker_image` with the
missing-blob fetch error until they were re-attributed to an open milestone
and promoted (!332).

## Stale stable base

Symptom: `release merge` refuses with `stable moved`.

1. Regenerate: re-run `release plan` against the new stable tip, prepare,
   and open a fresh promotion MR. The old MR is abandoned (never merged).
2. Never merge a stale candidate: its validation pipeline tested a tree
   that no longer matches what would land.

## Failed validation

Symptom: the MR pipeline's `validate_promotion` job red.

- The controller refuses to merge (`no successful validate_promotion`).
  Fix the code or the validation, push to the promotion branch, and let
  the pipeline rerun. The merge gate re-checks the pipeline SHA.

## Source branch moved after validation

Symptom: `release merge` refuses with `source branch ... is not the
validated source`.

- A force-push or extra commit changed the branch after the pipeline ran.
  Re-prepare and re-open (a new digest, a new MR); never trust a pipeline
  whose SHA does not match the tip.

## Unauthorized or manual stable merge

Symptom: `release merge` or the stable pipeline's `verify` reports a
wrong merge shape or a tree mismatch (`a race or unauthorized merge`).

1. STOP: do not publish; the stable pipeline refuses on its own.
2. Inspect `git log stable` and the audit log to identify the merge.
3. Recover through a reviewed corrective MR (a revert promotion with its
   own plan, prepared from the current stable tip). Never reset or
   rewrite stable.
4. Record the incident in the promotion MR and the release issue.

## Stalled release registration / partial artifact upload

Symptom: the stable pipeline is green but the manifest, the GitLab
Release, the registry files or the GitHub release are missing.

1. `python3 -m release resume --version <V>` reports what exists.
2. The pipeline's steps are idempotent per version: a retried pipeline
   re-uploads only what is missing and refuses a version reallocation
   with different content. `python3 -m release resume --version <V>
   --retry` retriggers a failed pipeline.
3. If the pipeline is green but metadata is still missing (registry
   outage during the release step), complete that single step by hand
   with the same URLs the job logs, then `python3 -m release publish
   --version <V>` to verify and close the milestones.

## Stale publication attempts

Symptom: `a newer stable publication exists` in the pipeline or the
ordering guard refuses an upload.

- An older pipeline must never overwrite a newer publication. Verify the
  newer publication is complete (`resume`), then abandon the older
  pipeline. Nothing to recover if the newer one is intact.

## Interrupted bootstrap

The bootstrap (work item #1348) publishes exactly the recorded baseline
version: `JIPIPE_RELEASE_BASELINE_SHA` + `JIPIPE_RELEASE_BASELINE_VERSION`
select the bootstrap path in `publish_stable`. If the bootstrap pipeline
fails partway, fix the cause and retry the pipeline; the version is the
fixed baseline version and all steps are idempotent. The `stable` branch
protection is applied only after the bootstrap publication is verified.

## Duplicate retries

Every publication step is keyed by the version and refuses to allocate a
version to different content. A retry reuses the pipeline's IID. If two
pipelines raced, the ordering guard stops the older one; reconcile with
`resume` and keep the newer publication.

## Manual override of a classification

A unit without a `semver::*` marker blocks the plan. Record a reviewed
override instead of guessing:

```sh
python3 -m release classify --source-sha <sha> \
    --override-bump none --override-reason "reviewed: docs only" \
    --recorded-by <maintainer>
```

Re-run `release plan`; the recorded override classifies the unit. The
override and the model decision are persisted as separate records
(`<sha>.override.json` / `<sha>.json`) under the classifications
directory; both survive and the override wins. Note that the
classifications directory is working-tree-local: the durable
classification evidence for a published version is the promotion MR
description (which the controller renders from the plan), so keep the
records until the promotion is merged.
