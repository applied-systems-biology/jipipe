"""Per-MR version reconciliation (Phase 6 task 5.3, design 3.2).

Master's POM base x.y must reflect its content as each merge lands. Every
MR pipeline runs this reconciler: it derives the required x.y for the MR
(master's POM base advanced by the MR's semver::* bump), compares it with
the MR branch's POM base, and - when they differ - commits the corrected
version lines onto the MR branch as the release bot and pushes, which
retriggers the pipeline; the next run reaches the fixpoint.

Decision 2026-12-06 (maintainer): the bump comes ONLY from the MR's
semver::* marker. Agents set the label when they open an MR; a missing
(or conflicting) marker fails the job with a clear message. The Pi path
of design 3.2 is dropped for now.

CI contract (stdlib-only; the image has no PyYAML):
- the job runs on MR pipelines only and skips non-master targets and
  controller-generated promotion MRs;
- the push credential is the masked, NON-protected Developer-role
  project access token in VERSION_RECONCILE_TOKEN (protected variables
  do not reach MR pipelines; a job-token push would not retrigger the
  pipeline);
- after a reconciliation the job exits non-zero ("version reconciled,
  rerunning") - the push-triggered pipeline is the MR's new head
  pipeline and reaches the fixpoint.
"""
import re
import subprocess
import sys

from release.poms import (
    base_xy,
    normalize_pom_versions,
    normalized_version,
    project_version_from_pom_text,
    read_project_version,
)
from release.semver import MARKER_TO_BUMP, advance_xy

BOT_NAME = "JIPipe Release Bot"
BOT_EMAIL = "release-bot@noreply.hki-jena.de"

# the version-line shape a bot commit may touch
_VERSION_LINE = re.compile(r"^\s*<version>[^<]*</version>\s*$")


class ReconcileError(Exception):
    """The MR cannot be reconciled; the job fails closed."""


def marker_bump(labels):
    """(bump, marker) from the MR labels, or None when no marker is set.

    A conflicting set (e.g. semver::minor and semver::major together)
    fails closed: guessing one of them would silently decide a version.
    """
    detected = {}
    for label in labels or ():
        text = str(label).strip()
        if text in MARKER_TO_BUMP:
            detected[MARKER_TO_BUMP[text]] = text
    if not detected:
        return None
    if len(detected) > 1:
        raise ReconcileError(
            "conflicting semver markers on the MR ("
            + ", ".join(sorted(detected.values()))
            + "); keep exactly one"
        )
    (bump, marker), = detected.items()
    return bump, marker


def read_project_version_of_ref(repo, ref):
    """The root pom.xml project version at a git ref."""
    result = subprocess.run(
        ["git", "-C", str(repo), "show", f"{ref}:pom.xml"],
        capture_output=True,
        text=True,
    )
    if result.returncode != 0:
        raise ReconcileError(
            f"cannot read pom.xml at {ref}: {result.stderr.strip()}"
        )
    return project_version_from_pom_text(result.stdout)


def _git(repo, *args):
    result = subprocess.run(
        ["git", "-C", str(repo), *args],
        capture_output=True,
        text=True,
    )
    if result.returncode != 0:
        raise ReconcileError(
            f"git {' '.join(args)} failed: {result.stderr.strip()}"
        )
    return result.stdout.strip()


def plan(repo, master_ref, labels):
    """The reconciliation requirement for the branch checked out in repo.

    Returns (current_xy, master_xy, required_xy, bump, marker,
    action) where action is "pass" (the branch already carries the
    required base) or "commit" (the bot must write the corrected
    version lines). Fails closed when no marker is set.
    """
    detected = marker_bump(labels)
    if detected is None:
        raise ReconcileError(
            "no semver::* marker on the MR; set semver::minor, semver::major "
            "or semver::nobump so the released version can be derived "
            "(agents set it when opening the MR; maintenance-only changes "
            "use semver::nobump)"
        )
    bump, marker = detected
    master_xy = base_xy(read_project_version_of_ref(repo, master_ref))
    current_xy = base_xy(read_project_version(repo))
    required_xy = advance_xy(master_xy, bump)
    action = "pass" if current_xy == required_xy else "commit"
    return {
        "current_xy": current_xy,
        "master_xy": master_xy,
        "required_xy": required_xy,
        "bump": bump,
        "marker": marker,
        "action": action,
    }


def apply(repo, requirement):
    """Write the required base version onto the checkout's pom.xml files
    and commit as the release bot. Returns the new commit SHA.

    The bot commit touches version lines only - any other diff would be
    a bug (design 3.2 consequence) and fails the job.
    """
    old_version = read_project_version(repo)
    new_version = normalized_version(old_version, requirement["required_xy"])
    if old_version == new_version:
        raise ReconcileError(
            f"the plan wants a commit but the version is already {old_version}"
        )
    changed = normalize_pom_versions(repo, old_version, new_version)
    if not changed:
        raise ReconcileError("no pom.xml carries the project version token")
    _assert_version_lines_only(repo, changed)
    _git(repo, "add", "--", *changed)
    commit = _git(
        repo,
        "-c",
        f"user.name={BOT_NAME}",
        "-c",
        f"user.email={BOT_EMAIL}",
        "commit",
        "-q",
        "-m",
        "chore: bump base version to {} (semver {})\n\n"
        "Reconciled by the release controller: master is at {}, the MR "
        "carries {}.\nThe version z stays the publication pipeline's "
        "IID.".format(
            requirement["required_xy"],
            requirement["bump"],
            requirement["master_xy"],
            requirement["marker"],
        ),
    )
    return _git(repo, "rev-parse", "HEAD")


def _assert_version_lines_only(repo, changed_paths):
    """Every staged diff line must be a version token in a pom.xml."""
    diff = _git(repo, "diff", "--unified=0", "--staged", "--", *changed_paths)
    for line in diff.splitlines():
        if line.startswith(("+++", "---", "diff ", "index ", "@@")):
            continue
        if not (line.startswith("+") or line.startswith("-")):
            continue
        if not _VERSION_LINE.match(line[1:]):
            raise ReconcileError(
                "the reconciler commit would change more than version "
                f"lines: {line!r}"
            )


def push(repo, source_branch, push_url):
    """Push the checkout's HEAD to the MR's source branch."""
    _git(repo, "push", "-q", push_url, f"HEAD:refs/heads/{source_branch}")


def build_push_url(repository, token):
    """The authenticated push URL for the MR's source branch.

    CI_REPOSITORY_URL embeds the job-token credentials
    (https://gitlab-ci-token:TOKEN@host/path.git); any existing userinfo
    is stripped before the reconciler credentials are injected, because a
    URL with two auth blocks is rejected by the git/http client
    ("URL rejected: Port number was not a decimal number", seen live on
    the first real reconciler run, 2026-12-11). Returns None when there
    is nothing to build from (no token, or a non-http repository URL).
    """
    if not token:
        return None
    if not (repository.startswith("http://") or repository.startswith("https://")):
        return None
    # the same host/path, authenticated as the reconciler token
    without_userinfo = re.sub(r"(https?://)[^/@]+@", r"\1", repository)
    return re.sub(r"(https?://)", r"\1reconciler:" + token + "@", without_userinfo)


def reconcile(repo, source_branch, target_branch, labels, master_ref="origin/master",
              push_url=None):
    """One reconciler run. Returns ("skipped"|"pass"|"reconciled", message).

    skipped: the MR is not the reconciler's business (non-master target,
    controller-generated promotion source).
    pass: fixpoint - nothing to write.
    reconciled: the bot commit exists and was pushed (when push_url is
    given); the caller must exit non-zero so the rerun takes over.
    """
    if target_branch != "master":
        return "skipped", (
            f"the reconciler manages master only (target: {target_branch})"
        )
    if source_branch.startswith("promotion/"):
        return "skipped", (
            "controller-generated promotion MRs carry their own POM "
            "normalization"
        )
    requirement = plan(repo, master_ref, labels)
    if requirement["action"] == "pass":
        return "pass", (
            "the MR base {} already matches master {} advanced by {}".format(
                requirement["current_xy"],
                requirement["master_xy"],
                requirement["bump"],
            )
        )
    new_sha = apply(repo, requirement)
    message = "version reconciled to {} ({}); rerunning".format(
        requirement["required_xy"], requirement["marker"]
    )
    if push_url:
        push(repo, source_branch, push_url)
        message += "; pushed to " + source_branch
    return "reconciled", message


def main(argv=None):
    import argparse
    import os
    import sys

    parser = argparse.ArgumentParser(
        prog="release.reconcile",
        description="the per-MR version reconciler (design 3.2)",
    )
    parser.add_argument("--repo", default=".")
    parser.add_argument("--source-branch", required=True)
    parser.add_argument("--target-branch", required=True)
    parser.add_argument(
        "--labels",
        default="",
        help="comma-separated MR labels; when absent, the labels are "
        "fetched from GitLab with --mr-iid and GITLAB_API_TOKEN",
    )
    parser.add_argument("--mr-iid", type=int, default=None)
    parser.add_argument(
        "--gitlab-url",
        default=os.environ.get("CI_API_V4_URL", ""),
        help="the GitLab API base (CI_API_V4_URL)",
    )
    parser.add_argument(
        "--project-id",
        default=os.environ.get("CI_PROJECT_ID", ""),
    )
    parser.add_argument(
        "--master-ref",
        default="origin/master",
        help="the ref master's POM is read from (fetched by the caller)",
    )
    args = parser.parse_args(argv)

    labels = [label for label in args.labels.split(",") if label.strip()]
    if not labels:
        token = os.environ.get("GITLAB_API_TOKEN", "")
        if not (args.mr_iid and args.gitlab_url and token and args.project_id):
            print(
                "version_reconcile: FAIL: no labels given and none can be "
                "fetched (need --mr-iid, --gitlab-url, --project-id and "
                "GITLAB_API_TOKEN)"
            )
            return 1
        from release.gitlab import GitLabClient

        client = GitLabClient(
            base_url=args.gitlab_url,
            project_id=args.project_id,
            token=token,
        )
        merge_request = client.get(f"merge_requests/{args.mr_iid}")
        labels = merge_request.get("labels", [])

    push_token = os.environ.get("VERSION_RECONCILE_TOKEN", "")
    push_url = None
    if push_token:
        repository = os.environ.get("CI_REPOSITORY_URL", "")
        push_url = build_push_url(repository, push_token)
    try:
        outcome, message = reconcile(
            args.repo,
            args.source_branch,
            args.target_branch,
            labels,
            master_ref=args.master_ref,
            push_url=push_url,
        )
    except ReconcileError as error:
        print(f"version_reconcile: FAIL: {error}")
        return 1
    if outcome == "reconciled":
        if not push_url:
            print(
                "version_reconcile: FAIL: " + message + " - but "
                "VERSION_RECONCILE_TOKEN is not set, so the correction "
                "cannot be pushed. Create a masked, NON-protected project "
                "access token (Developer role, write_repository scope) in "
                "the CI/CD variable VERSION_RECONCILE_TOKEN."
            )
            return 1
        print("version_reconcile: " + message)
        return 1
    print("version_reconcile: OK (" + outcome + "): " + message)
    return 0


if __name__ == "__main__":
    sys.exit(main())
