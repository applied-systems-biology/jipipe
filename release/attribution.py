"""Attribution resolution for integration units (plan task 3.3).

Aggregates explicit release evidence for each unit: the MR's milestone
and description references plus the commit's release trailers
(Milestone-ID, Issue, Release-Class, Reason) parsed with real
interpret-trailers. Contradictory evidence fails closed; an MR-wide
milestone never silently overrides different trailer evidence - it only
refines when it is a subset of the trailer-declared milestones.
"""

import re
import subprocess
from dataclasses import dataclass, field

from release.semver import MARKER_TO_BUMP
from release.units import ReleaseError, UnitEnumerator

_ALLOWED_RELEASE_CLASSES = ("independent-fix", "master-only")

_ISSUE_PATTERN = re.compile(r"(?:closes|resolves|fixes|relates to)\s+#(\d+)", re.IGNORECASE)


def _git_input(args, stdin_text):
    result = subprocess.run(
        ["git", *args],
        input=stdin_text,
        capture_output=True,
        text=True,
    )
    if result.returncode != 0:
        raise ReleaseError(f"git {' '.join(args)} failed: {result.stderr.strip()}")
    return result.stdout


def commit_trailers(repo, sha):
    """Parse a commit's trailer block into {name: [values]}."""
    message = _git_input(["-C", str(repo), "show", "-s", "--format=%B", sha], "")
    parsed = _git_input(["interpret-trailers", "--parse"], message)
    trailers = {}
    for line in parsed.splitlines():
        if ":" not in line:
            continue
        name, _, value = line.partition(":")
        trailers.setdefault(name.strip(), []).append(value.strip())
    return trailers


@dataclass
class Attribution:
    sha: str
    milestone_ids: list = field(default_factory=list)
    issue_iids: list = field(default_factory=list)
    release_class: str = None
    reason: str = None
    mr_iids: list = field(default_factory=list)
    flags: list = field(default_factory=list)
    # the unit's semver marker from its MRs' labels (design 3.2); None when
    # the MRs declare nothing (a recorded decision or override classifies
    # the unit instead)
    semver_marker: str = None


class AttributionResolver:
    def __init__(self, repo, mr_provider=None, mainline_branch="master"):
        self.repo = str(repo)
        self.mr_provider = mr_provider or (lambda sha: [])
        self.enumerator = UnitEnumerator(repo, mr_provider=mr_provider, mainline_branch=mainline_branch)

    def resolve_all(self, baseline, head):
        units = self.enumerator.enumerate(baseline, head)
        return {unit.sha: self.resolve_unit(unit) for unit in units}

    def resolve_unit(self, unit):
        trailers = commit_trailers(self.repo, unit.sha)
        attribution = Attribution(sha=unit.sha, mr_iids=list(unit.mr_iids))

        trailer_milestones = self._parse_milestone_trailers(trailers, unit.sha)
        mr_milestones = self._mr_milestone_ids(unit)
        attribution.milestone_ids = self._reconcile_milestones(
            trailer_milestones, mr_milestones, unit.sha
        )

        attribution.issue_iids = self._collect_issues(trailers, unit)

        release_class_values = trailers.get("Release-Class", [])
        if release_class_values:
            release_class = release_class_values[0]
            if release_class not in _ALLOWED_RELEASE_CLASSES:
                raise ReleaseError(
                    f"unknown Release-Class '{release_class}' on unit {unit.sha[:12]} "
                    f"(allowed: {', '.join(_ALLOWED_RELEASE_CLASSES)})"
                )
            attribution.release_class = release_class
        reason_values = trailers.get("Reason", [])
        attribution.reason = reason_values[0] if reason_values else None

        markers = self._mr_semver_markers(unit)
        if len(markers) > 1:
            attribution.flags.append("conflicting-semver-markers")
        elif markers:
            attribution.semver_marker = next(iter(markers))

        if not attribution.milestone_ids and attribution.release_class is None:
            attribution.flags.append("unattributed")
        if attribution.release_class == "master-only" and not attribution.reason:
            attribution.flags.append("master-only-requires-reason")
        if attribution.release_class == "independent-fix" and not attribution.issue_iids:
            attribution.flags.append("independent-fix-requires-issue")
        return attribution

    def _parse_milestone_trailers(self, trailers, sha):
        milestones = []
        for value in trailers.get("Milestone-ID", []):
            try:
                milestones.append(int(value))
            except ValueError:
                raise ReleaseError(
                    f"Milestone-ID trailer must be an integer project milestone id, "
                    f"got '{value}' on unit {sha[:12]}"
                )
        return set(milestones)

    def _mr_milestone_ids(self, unit):
        """Distinct GitLab milestone ids declared by the unit's MRs."""
        ids = set()
        for mr in self.mr_provider(unit.sha):
            milestone = mr.get("milestone")
            if milestone and milestone.get("id") is not None:
                ids.add(int(milestone["id"]))
        return ids

    def _mr_semver_markers(self, unit):
        """Distinct semver::* markers declared by the unit's MR labels."""
        markers = set()
        for mr in self.mr_provider(unit.sha):
            for label in mr.get("labels") or []:
                if label in MARKER_TO_BUMP:
                    markers.add(label)
        return markers

    def _collect_issues(self, trailers, unit):
        issues = set()
        for value in trailers.get("Issue", []):
            digits = value.lstrip("#")
            if not digits.isdigit():
                raise ReleaseError(
                    f"Issue trailer must be a project-local iid, got '{value}' "
                    f"on unit {unit.sha[:12]}"
                )
            issues.add(int(digits))
        for mr in self.mr_provider(unit.sha):
            description = mr.get("description") or ""
            for match in _ISSUE_PATTERN.finditer(description):
                issues.add(int(match.group(1)))
        return sorted(issues)

    def _reconcile_milestones(self, trailer_ids, mr_ids, sha):
        if trailer_ids and mr_ids and not (trailer_ids <= mr_ids or mr_ids <= trailer_ids):
            raise ReleaseError(
                f"contradictory milestone evidence on unit {sha[:12]}: "
                f"MR declares {sorted(mr_ids)}, trailers declare {sorted(trailer_ids)}"
            )
        return sorted(trailer_ids | mr_ids)
