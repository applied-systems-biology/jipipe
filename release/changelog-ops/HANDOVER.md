# Changelog housekeeping - ops handover (work item #1440)

> **UPDATE 2026-12-07 (publish complete):** the gated publish has run from
> this handover on a second PC. All 23 released versions are PUBLISHED
> (1324 items incl. the hand-added 4.0.0 morphology item, #1441); the 300
> pending 6.0.0 items remain Draft for #1442 (CI stamping). Live findings:
> Squidex 7.x needs the status endpoint for publishing (fixed in
> 9dbc644fc5 - the mocked tests never caught it because the gated path had
> never run live), and the site's changelog query does not paginate past
> Squidex's 200-per-page cap (tracked as a jipipe-cms-website work item).
> The report snapshots in this directory reflect the final published state.

State snapshot of the 2026-12-06 housekeeping run so another agent (or
person) can take over at any point. The authoritative decision record is
the SDD ledger on the workstation that ran the ops (path below); this
file plus the plan and spec carry everything else.

## What this is

`release/changelog.py` (+ `changelog_cms.py`, `changelog_llm.py`, the
podman runner) drafts structured `changelog-item` CMS entries (Squidex,
app `jipipe-website`) from git history: one item per work item / MR /
standalone commit per release, plus one curated highlights item per
release (intro + screenshots copied verbatim from the legacy blob), plus
a blob-parse fallback for 1.72.0. Draft-first: imports NEVER publish;
a per-release verification report gates the approved bulk publish.

- Spec: `jipipe-cms-website` repo, `docs/superpowers/specs/2026-12-06-changelog-and-version-archive-design.md` (section 2 payload contract, section 5 housekeeping)
- Plan: same repo, `docs/superpowers/plans/2026-12-06-changelog-housekeeping-port-recovery.md` (also committed in THIS repo under `docs/superpowers/plans/`)
- SDD ledger (all rulings, findings, per-phase results): `/fastdata/src/jipipe-cms-website/.superpowers/sdd/2026-12-06-changelog-housekeeping-port-recovery/progress.md`

## State as of 2026-12-06 (late evening)

- Branch `1440-changelog-housekeeping`, all commits pushed, final
  whole-branch review clean (0 Critical; the one Important + 11 minors
  fixed in `d378db35c6`), suite 255/255.
- CMS: 1215 draft items across all 23 released versions (1.72.0 via the
  blob fallback), curated highlights on every release that has blob
  content, 235 screenshot image nodes preserved, generic class covers
  attached, **0 items published - the live site is untouched**.
- Pending import (5.3.0..HEAD, the 6.0.0 changelog, 394 units) was
  running when this file was written; check the work item or the CMS
  for its result (slug prefix `pending-`).
- Known accepted skip: 4.0.0 group `pending-f879260a4329` ("Implementation
  for AMF, MFC, and MTC") - the weser proxy deterministically drops that
  LLM request (see Gotchas). Add the item by hand in the CMS later, or
  re-run the 4.0.0 import: everything else is cache-hit, only that group
  re-drafts.

## Remote takeover (another PC, no access to this workstation)

Everything needed lives in THIS repository on branch
`1440-changelog-housekeeping`:

```bash
git clone https://asb-git.hki-jena.de/RGerst/jipipe.git   # GitLab account with Developer+ role
cd jipipe && git checkout 1440-changelog-housekeeping
```

- `release/changelog-ops/report/` - the FULL per-release verification
  report (the publish-gate reading material).
- `release/changelog-ops/decision-cache.snapshot.tgz` - the LLM decision
  cache, digests are machine-independent: untar into a work dir's
  `.releases/changelog-decisions/` and re-runs cost zero LLM calls.
- `release/changelog-ops/plan-source.snapshot.json` - version ->
  range_base mapping.

**Credentials do NOT live in the repo** - request these out-of-band
(from Ruman) and place them as follows:

| Credential | Scope | Runner default location |
|---|---|---|
| Squidex client secret (client `jipipe-website:opencode`) | Squidex app `jipipe-website`, content + assets write | `/home/<you>/tmp/squidex-secret.txt` or env `SQUIDEX_CLIENT_SECRET` |
| GitLab API token | `read_api` + `read_repository` (attribution only; publishing MRs needs your own account) | `/home/<you>/tmp/gitlab-api-token.txt` or env `JIPIPE_RELEASE_GITLAB_TOKEN` |
| LLM gateway key | `https://asb-llm.hki-jena.de/v1`, OpenAI-compatible, model `aquifer` | none - set `LLM_BASE_URL`, `LLM_API_KEY`, `LLM_MODEL` |

The runner resolves files relative to the HOME of the invoking user
(`/home/ruman/...` in the paths below is the original workstation); on
another PC either create the same paths or export the env overrides.
CMS: `https://asb-cms.hki-jena.de` (app `jipipe-website`; web UI for
hand-editing: `/app/jipipe-website`).

The original SDD workspace (full logs, ledger) is NOT required - the
ledger snapshot and this directory carry everything.

## Where state lives (workstation `/fastdata/src/jipipe-cms-website`)

- SDD workspace: `.superpowers/sdd/2026-12-06-changelog-housekeeping-port-recovery/`
  - `jipipe.git` - bare GitHub mirror with all 27 `pom-jipipe-*` tags
    (re-clone: `git clone --mirror https://github.com/applied-systems-biology/jipipe.git jipipe.git`)
  - `work/` - CLI cwd: `.releases/` holds the decision cache
    (`changelog-decisions/`, ~1800 digests), skip log
    (`import-skips.jsonl`), covers state (`changelog-covers.json`);
    `plan-source.json` (the version -> range_base mapping), `report/`
    (the verification report), `logs/`
  - Losing the decision cache is SAFE: re-runs re-draft (costs LLM
    calls, results land in the same items via slug idempotency).
- Credentials (paths only, never commit values):
  - Squidex owner client secret: `/home/ruman/tmp/squidex-secret.txt`
    (client id `jipipe-website:opencode`)
  - GitLab API token (read scopes): `/home/ruman/tmp/gitlab-api-token.txt`
  - LLM gateway key: `~/.config/opencode/opencode.jsonc`, provider
    `asb-hki` -> `settings.apiKey` (gateway `https://asb-llm.hki-jena.de/`,
    OpenAI-compatible under `/v1`, model `aquifer`)

## How to run

All ops go through the podman runner (credentials travel via a 0600 env
file that is deleted on exit; mirror + release package mount read-only):

```bash
export JIPIPE_CHANGELOG_MIRROR=<path-to-jipipe.git>
export JIPIPE_CHANGELOG_WORKDIR=<writable work dir>   # also the CLI cwd
release/changelog-podman.sh plan-source --repo /mirror
release/changelog-podman.sh import-range --repo /mirror --version 4.0.0 \
    --baseline <range_base from plan-source> --curated highlights --apply
release/changelog-podman.sh import-range --repo /mirror --pending \
    --baseline <recovery range_base> --apply
release/changelog-podman.sh attach-covers --apply          # versioned items
release/changelog-podman.sh attach-covers --pending --apply
release/changelog-podman.sh report --out /work/report      # CONTAINER path!
release/changelog-podman.sh publish --version 1.75.2 --apply   # gated!
release/changelog-podman.sh publish --pending --apply          # after CI stamp
```

The `run-*.sh` scripts next to this file are the as-run drivers of the
2026-12-06 port (workspace paths included - they document what actually
ran; adapt paths before reusing). Rule of thumb: every import is
idempotent and resumable - re-running only re-drafts uncached groups and
updates the rest in place.

## Remaining work (also tracked as work items)

1. **Publish gate (human)**: Ruman reviews the verification report
   (`work/report/`, regenerated by the last driver step), then guarded
   publish per version. Reviewer recommendation: smoke-publish ONE small
   version first (1.75.2), verify the live page renders the new panel
   and other versions still show legacy blobs, then bulk.
2. **Pending items** publish only AFTER CI stamping exists (Plan C
   automation) - tracked in a follow-up work item; must be live before
   6.0.0 ships.
3. **Post-hoc**: the 4.0.0 morphology item (see known skip above) -
   tracked in a follow-up work item.
4. **Merge**: MR `1440-changelog-housekeeping` -> master with the
   `semver::nobump` label referencing #1440, then delete the branch.

## Gotchas (each one bit us once)

- **weser** (the IT-run Apache proxy in front of `asb-llm.hki-jena.de`)
  sometimes refuses to pass certain inputs: the request hangs ~300 s and
  then fails (timeout or 404). Deterministic per identical request
  bytes. Do not chase it (Ruman's ruling): the engine fails closed per
  group, logs to the skip log, continues; re-runs retry only uncached
  groups. `LLM_TIMEOUT_SECONDS` (default 180) tunes the read timeout;
  the podman runner passes it through.
- The content API serves Published only by default; the client sends
  `X-Unpublished: 1` for draft-aware upserts. Slugs are immutable
  (unique index): re-runs resolve items by exact slug, pending alias
  prefix, or `source-shas` provenance - never by re-creating.
- The report/publish `--out` paths are CONTAINER paths (`/work/...`);
  a host path writes into the ephemeral container filesystem.
- `git log --format=%s` in the old eras yields subjects starting with
  `*`/`+` - harmless, ~2300 commits.
- The CLI echoes its active decision-cache and skip-log paths on every
  import; a wrong cwd silently degrades to re-drafting.
