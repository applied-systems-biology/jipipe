"""The MR gate (plan task 5.2, work item #1373).

Fails an MR pipeline when the MR's own milestone and the milestones of
all linked work items are absent or closed; warns on a missing
semver::* marker without failing. Runs as
`python3 -m release.mrgate` in an MR pipeline; the job token provides
read access to the project's own API.
"""

import os
import re
import sys
from dataclasses import dataclass, field

from release.gitlab import GitLabClient

_LINKED_PATTERN = re.compile(
    r"(?:closes|fixes|resolves|relates to)\s+#(\d+)", re.IGNORECASE
)


def linked_issue_iids(description):
    """Project-local issue iids referenced by the MR description."""
    return [int(match) for match in _LINKED_PATTERN.findall(description or "")]


@dataclass
class GateDecision:
    status: str  # 'pass' | 'fail'
    reasons: list = field(default_factory=list)
    warnings: list = field(default_factory=list)


def gate_decision(merge_request, issues_by_iid):
    """Compute the gate decision from the MR and its linked issues.

    merge_request: GitLab MR JSON (milestone, labels, description).
    issues_by_iid: iid -> GitLab issue JSON for every linked reference.
    """
    reasons = []
    warnings = []

    milestone = _first_open_milestone(
        [merge_request.get("milestone")]
        + [issue.get("milestone") for issue in issues_by_iid.values()]
    )
    if milestone is None:
        if _any_milestone(
            [merge_request.get("milestone")]
            + [issue.get("milestone") for issue in issues_by_iid.values()]
        ):
            reasons.append(
                "the MR's milestone and the milestones of all linked work items "
                "are closed; a milestone must be open (work item #1348)"
            )
        else:
            reasons.append(
                "no milestone on the MR or on any linked work item; attach the "
                "MR to an open project milestone (work item #1348)"
            )
    if not any(
        str(label).startswith("semver::") for label in merge_request.get("labels", [])
    ):
        warnings.append(
            "no semver::* marker on the MR; the release classification will be "
            "derived automatically"
        )
    return GateDecision(
        status="fail" if reasons else "pass", reasons=reasons, warnings=warnings
    )


def _any_milestone(milestones):
    return any(milestone for milestone in milestones)


def _first_open_milestone(milestones):
    for milestone in milestones:
        if milestone and milestone.get("state") == "active":
            return milestone
    return None


def main(argv=None):
    project_id = os.environ.get("CI_PROJECT_ID")
    api_url = os.environ.get("CI_API_V4_URL")
    mr_iid = os.environ.get("CI_MERGE_REQUEST_IID")
    job_token = os.environ.get("CI_JOB_TOKEN")
    if not all([project_id, api_url, mr_iid, job_token]):
        print(
            "mr_gate must run in a merge request pipeline "
            "(CI_MERGE_REQUEST_IID and CI_JOB_TOKEN are required)",
            file=sys.stderr,
        )
        return 2
    client = GitLabClient(
        base_url=api_url,
        project_id=project_id,
        token=job_token,
        auth_header="JOB-TOKEN",
    )
    merge_request = client.get(f"merge_requests/{mr_iid}")
    issues = {}
    for iid in linked_issue_iids(merge_request.get("description")):
        try:
            issues[iid] = client.get(f"issues/{iid}")
        except Exception as error:  # noqa: BLE001 - fail closed with context
            print(f"mr_gate: could not resolve linked issue #{iid}: {error}", file=sys.stderr)
            print("mr_gate: FAIL (unresolvable linked work item)", file=sys.stderr)
            return 1
    decision = gate_decision(merge_request, issues)
    for warning in decision.warnings:
        print(f"mr_gate: WARNING: {warning}")
    for reason in decision.reasons:
        print(f"mr_gate: {reason}")
    if decision.status == "fail":
        print("mr_gate: FAIL")
        return 1
    print("mr_gate: PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
