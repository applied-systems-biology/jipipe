"""Tests for the MR gate decision logic (plan task 5.2, #1373).

The gate fails an MR whose own milestone and the milestones of all
linked work items are absent or closed; it warns (never fails) on a
missing semver::* marker. Pure decision logic - the API glue lives in
main().
"""

from release.mrgate import gate_decision, linked_issue_iids


def mr(milestone=None, labels=(), description=""):
    return {
        "iid": 300,
        "milestone": milestone,
        "labels": list(labels),
        "description": description,
    }


def issue(iid, milestone=None, state="opened"):
    return {"iid": iid, "milestone": milestone, "state": state}


ACTIVE = {"id": 42, "iid": 9, "title": "A milestone", "state": "active"}
CLOSED = {"id": 42, "iid": 9, "title": "A milestone", "state": "closed"}


def test_no_milestone_anywhere_fails():
    decision = gate_decision(mr(), {})
    assert decision.status == "fail"
    assert any("milestone" in reason for reason in decision.reasons)


def test_mr_milestone_active_passes():
    decision = gate_decision(mr(milestone=ACTIVE), {})
    assert decision.status == "pass"
    assert decision.reasons == []


def test_linked_issue_milestone_active_passes():
    # the OR rule: the milestone may sit on a linked work item
    decision = gate_decision(
        mr(description="Closes #429"), {429: issue(429, milestone=ACTIVE)}
    )
    assert decision.status == "pass"


def test_closed_milestone_fails():
    decision = gate_decision(mr(milestone=CLOSED), {})
    assert decision.status == "fail"
    assert any("closed" in reason for reason in decision.reasons)


def test_closed_milestone_on_linked_item_does_not_satisfy():
    decision = gate_decision(
        mr(description="Closes #429"), {429: issue(429, milestone=CLOSED)}
    )
    assert decision.status == "fail"


def test_missing_semver_marker_warns_but_passes():
    decision = gate_decision(mr(milestone=ACTIVE), {})
    assert decision.status == "pass"
    assert any("semver" in warning for warning in decision.warnings)


def test_semver_marker_suppresses_the_warning():
    decision = gate_decision(mr(milestone=ACTIVE, labels=["semver::minor"]), {})
    assert decision.status == "pass"
    assert decision.warnings == []


def test_linked_issue_references_are_parsed():
    assert linked_issue_iids("Closes #429, relates to !240 and fixes #7") == [429, 7]


def test_merged_linked_issue_with_open_milestone_still_satisfies():
    # the work item may be closed (its MR merged); the milestone state is
    # what the gate checks
    decision = gate_decision(
        mr(description="Closes #429"),
        {429: issue(429, milestone=ACTIVE, state="closed")},
    )
    assert decision.status == "pass"
