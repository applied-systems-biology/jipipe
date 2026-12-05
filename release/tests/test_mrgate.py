"""Tests for the MR gate decision logic (plan task 5.2, #1373).

The gate fails an MR whose own milestone and the milestones of all
linked work items are absent or closed; it warns (never fails) on a
missing semver::* marker. Pure decision logic - the API glue lives in
main().
"""

from release.mrgate import gate_decision, linked_issue_iids, main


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


def test_main_without_the_api_token_fails_with_instructions(monkeypatch, capsys):
    # The gate authenticates with a PAT (project access token) in a masked,
    # non-protected CI/CD variable - NOT the job token (maintainer ruling
    # 2026-12-05: historic job-token issues on this instance since the new
    # permission system).
    for key in ("CI_PROJECT_ID", "CI_API_V4_URL", "CI_MERGE_REQUEST_IID"):
        monkeypatch.setenv(key, {"CI_PROJECT_ID": "131", "CI_API_V4_URL": "https://gitlab.example/api/v4", "CI_MERGE_REQUEST_IID": "257"}[key])
    monkeypatch.delenv("GITLAB_API_TOKEN", raising=False)
    code = main([])
    assert code == 1
    err = capsys.readouterr().err
    assert "GITLAB_API_TOKEN" in err
    assert "read_api" in err


def test_main_outside_an_mr_pipeline_fails_cleanly(monkeypatch, capsys):
    monkeypatch.delenv("CI_MERGE_REQUEST_IID", raising=False)
    monkeypatch.setenv("GITLAB_API_TOKEN", "pat")
    code = main([])
    assert code == 2
    assert "merge request pipeline" in capsys.readouterr().err


def test_merged_linked_issue_with_open_milestone_still_satisfies():
    # the work item may be closed (its MR merged); the milestone state is
    # what the gate checks
    decision = gate_decision(
        mr(description="Closes #429"),
        {429: issue(429, milestone=ACTIVE, state="closed")},
    )
    assert decision.status == "pass"


def test_controller_promotion_mr_is_exempt_from_the_milestone_rule():
    """Phase 6: the controller generates the promotion MR (source branch
    promotion/<digest>, target stable) and the brief forbids setting the
    singular MR milestone field - the included milestones live in the
    description and the structured plan. The exemption must cover both the
    milestone rule and the semver warning."""
    promotion = mr(description="Promotion 0123456789ab: Wave A", labels=[])
    promotion["source_branch"] = "promotion/0123456789ab"
    promotion["target_branch"] = "stable"
    decision = gate_decision(promotion, {})
    assert decision.status == "pass"
    assert decision.warnings == []


def test_promotion_branch_mr_into_master_is_not_exempt():
    """Only promotion -> stable is controller-generated; anything else on
    a promotion-named branch stays subject to the normal gate."""
    odd = mr(description="Promotion 0123456789ab")
    odd["source_branch"] = "promotion/0123456789ab"
    odd["target_branch"] = "master"
    decision = gate_decision(odd, {})
    assert decision.status == "fail"


def test_regular_mr_with_promotion_like_branch_prefix_is_not_exempt():
    """The exemption keys on the exact promotion branch shape, not on a
    human branch that merely starts with the word."""
    lookalike = mr(description="my work", labels=["semver::minor"])
    lookalike["source_branch"] = "promotion-templates-rework"
    lookalike["target_branch"] = "stable"
    decision = gate_decision(lookalike, {})
    assert decision.status == "fail"
