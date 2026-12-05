"""First-parent integration unit enumeration (plan task 3.2).

Walks master's first-parent history between the pinned baseline and a
head SHA and classifies each first-parent commit as an integration
unit: a direct/squash/FF-integrated commit is a single-parent unit, a
normal two-parent merge is one atomic merge-delta unit, an octopus
merge is flagged for reviewed handling. MR provenance comes from an
injectable provider (the GitLab commits/:sha/merge_requests lookup in
production); git itself is always real.
"""

import re
import subprocess
from dataclasses import dataclass, field

_REVERT_PATTERN = re.compile(r"This reverts commit ([0-9a-f]{7,40})", re.IGNORECASE)


class ReleaseError(Exception):
    """Raised when release controller invariants are violated."""


def _run(repo, *args):
    return subprocess.run(
        ["git", "-C", str(repo), *args],
        capture_output=True,
        text=True,
    )


def _git(repo, *args):
    result = _run(repo, *args)
    if result.returncode != 0:
        raise ReleaseError(f"git {' '.join(args)} failed: {result.stderr.strip()}")
    return result.stdout.strip()


@dataclass
class IntegrationUnit:
    sha: str
    parents: list
    kind: str  # 'direct' | 'merge-delta' | 'octopus'
    subject: str
    order: int
    mainline_parent: str = None
    revert_of: str = None
    mr_iids: list = field(default_factory=list)
    mr_target_master: bool = False
    flags: list = field(default_factory=list)

    def changed_files(self, repo):
        """Files changed by this unit's net delta against its mainline parent."""
        if self.kind == "merge-delta" or self.kind == "octopus":
            base = self.mainline_parent
        elif self.parents:
            base = self.parents[0]
        else:
            base = "4b825dc642cb6eb9a060e54bf8d69288fbee4904"  # empty tree
        output = _git(
            repo, "diff-tree", "-r", "--name-only", "--no-commit-id", base, self.sha
        )
        return [line for line in output.splitlines() if line]

    def _net_delta_base(self):
        """The base SHA the unit's net delta is measured against."""
        if self.kind in ("merge-delta", "octopus"):
            return self.mainline_parent
        if self.parents:
            return self.parents[0]
        return "4b825dc642cb6eb9a060e54bf8d69288fbee4904"  # empty tree


_SNAPSHOT_VERSION_LINE = re.compile(
    r"^\s*<version>\d+\.\d+\.\d+-SNAPSHOT</version>\s*$"
)


def is_version_only_commit(repo, unit):
    """True when a unit's net delta touches only pom.xml files and only
    -SNAPSHOT project version lines (design 3.2: master's version
    reconciler bot commits).

    The promotion must not replay those commits into stable - the
    promotion MR normalizes stable's POM itself. Anything else (a plain
    dependency bump, a pom content change) is real work and stays subject
    to attribution; a non-matching unit is never silently dropped.
    """
    try:
        files = unit.changed_files(repo)
    except ReleaseError:
        return False
    if not files or any(not name.endswith("pom.xml") for name in files):
        return False
    base = unit._net_delta_base()
    if base is None:
        return False
    result = _run(
        repo, "diff-tree", "-p", "--no-commit-id", base, unit.sha, "--", *files
    )
    if result.returncode != 0:
        return False
    changed_lines = [
        line[1:]
        for line in result.stdout.splitlines()
        if line[:1] in ("+", "-") and not line.startswith(("+++", "---"))
    ]
    return bool(changed_lines) and all(
        _SNAPSHOT_VERSION_LINE.match(line) for line in changed_lines
    )


class UnitEnumerator:
    def __init__(self, repo, mr_provider=None, mainline_branch="master"):
        self.repo = str(repo)
        self.mr_provider = mr_provider or (lambda sha: [])
        self.mainline_branch = mainline_branch

    def enumerate(self, baseline, head):
        baseline = _git(self.repo, "rev-parse", baseline)
        head = _git(self.repo, "rev-parse", head)
        if baseline == head:
            return []
        ancestor = subprocess.run(
            ["git", "-C", self.repo, "merge-base", "--is-ancestor", baseline, head],
            capture_output=True,
            text=True,
        )
        if ancestor.returncode != 0:
            raise ReleaseError(
                f"baseline {baseline[:12]} is not an ancestor of head {head[:12]}"
            )
        walk = _git(
            self.repo, "rev-list", "--reverse", "--first-parent", f"{baseline}..{head}"
        )
        shas = [line for line in walk.splitlines() if line]
        units = []
        previous = baseline
        for order, sha in enumerate(shas):
            units.append(self._classify(sha, order, previous, baseline))
            previous = sha
        return units

    def _revert_target(self, message, sha):
        """Resolve the 'This reverts commit <sha>' reference to a full sha.

        Returns (target_sha, flag): an unresolvable reference (unknown or
        abbreviated-to-nothing object) yields (None,
        'unresolvable-revert-reference') so the unit is flagged and blocked
        instead of aborting the whole walk.
        """
        match = _REVERT_PATTERN.search(message)
        if not match:
            return None, None
        reference = match.group(1)
        exists = _run(self.repo, "cat-file", "-e", f"{reference}^{{commit}}")
        if exists.returncode != 0:
            return None, "unresolvable-revert-reference"
        if len(reference) == 40:
            return reference, None
        return _git(self.repo, "rev-parse", f"{reference}^{{commit}}"), None

    def _classify(self, sha, order, previous, baseline):
        parents_output = _git(self.repo, "rev-list", "--parents", "-n", "1", sha)
        parts = parents_output.split()
        sha, parents = parts[0], parts[1:]
        message = _git(self.repo, "show", "-s", "--format=%B", sha)
        subject = message.splitlines()[0] if message.splitlines() else ""
        if len(parents) == 1:
            kind = "direct"
        elif len(parents) == 2:
            kind = "merge-delta"
        else:
            kind = "octopus"
        revert_target, revert_flag = self._revert_target(message, sha)
        unit = IntegrationUnit(
            sha=sha,
            parents=parents,
            kind=kind,
            subject=subject,
            order=order,
            mainline_parent=parents[0] if parents else None,
            revert_of=revert_target,
        )
        if revert_flag:
            unit.flags.append(revert_flag)
        if kind == "octopus":
            unit.flags.append("octopus")
        if parents and parents[0] != previous:
            if previous == baseline:
                raise ReleaseError(
                    f"baseline {baseline[:12]} is not on the first-parent path "
                    f"of the walked history (unit {sha[:12]} descends from "
                    f"{parents[0][:12]})"
                )
            unit.flags.append("parent1-not-mainline")
        merge_requests = self.mr_provider(sha)
        unit.mr_iids = [mr["iid"] for mr in merge_requests]
        unit.mr_target_master = any(
            mr.get("target_ref") == self.mainline_branch for mr in merge_requests
        )
        if unit.mr_iids and not unit.mr_target_master:
            unit.flags.append("mr-targets-other-branch")
        return unit
