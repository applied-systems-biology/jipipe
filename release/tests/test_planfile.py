"""Tests for the plan file format (Phase 6 task 6.1, review finding M8).

The canonical plan form is schema_version 2: unlike Phase 3's v1 form it
carries the unit and attribution flags, the attribution reason, the
dependency and coupling evidence, the readiness evidence and the
satisfied prerequisites. v1 files stay readable for inspection, but
prepare, open-mr and merge refuse them: old plans are regenerated before
use.
"""

import json

import pytest

from release.planfile import PlanError, load_plan
from release.planner import ReleasePlanner
from release.prepare import prepare
from release.tests.conftest import commit_file, nobump_mr_provider


def make_planner(repo, milestone_description="test milestone", published=()):
    return ReleasePlanner(
        repo,
        mr_provider=nobump_mr_provider(),
        milestone_descriptions={42: milestone_description},
        readiness=lambda milestone_id: (True, "acceptance issue is labeled release::ready"),
        published_milestones=published,
    )


@pytest.fixture
def planned(repo_factory):
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    head = commit_file(repo, "one.txt", "1", "work\n\nMilestone-ID: 42")
    plan = make_planner(repo).plan([42], baseline, head, stable_base=baseline)
    return repo, baseline, head, plan


def test_canonical_form_is_schema_version_2_with_evidence(planned):
    repo, baseline, head, plan = planned
    canonical = plan.canonical()
    assert canonical["schema_version"] == 2
    unit = canonical["units"][0]
    # unit and attribution evidence that v1 discarded
    assert "flags" in unit
    assert "attribution_reason" in unit
    assert "attribution_flags" in unit
    # readiness evidence per included milestone
    assert canonical["readiness"] == {
        "42": {"ready": True, "evidence": "acceptance issue is labeled release::ready"}
    }
    # dependency and coupling evidence, satisfied prerequisites
    assert canonical["dependencies"] == {"42": []}
    assert canonical["coupling_groups"] == [[42]]
    assert canonical["satisfied_prerequisites"] == []


def test_canonical_form_records_dependency_evidence(repo_factory):
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    # milestone 41 ships its own unit; it is already published, so the
    # dependency of 42 on 41 is satisfied rather than included
    commit_file(repo, "prereq.txt", "p", "prerequisite work\n\nMilestone-ID: 41")
    head = commit_file(repo, "one.txt", "1", "work\n\nMilestone-ID: 42")
    description = (
        "release milestone\n\n"
        "```yaml\n"
        "release_schema: 1\n"
        "depends_on_milestones: [41]\n"
        "```\n"
    )
    planner = ReleasePlanner(
        repo,
        mr_provider=nobump_mr_provider(),
        milestone_descriptions={42: description, 41: "earlier milestone"},
        readiness=lambda milestone_id: (True, "acceptance issue is labeled release::ready"),
        published_milestones={41},
    )
    plan = planner.plan([42], baseline, head, stable_base=baseline)
    canonical = plan.canonical()
    assert canonical["dependencies"] == {"42": [41]}
    assert canonical["satisfied_prerequisites"] == [41]
    assert canonical["milestone_ids"] == [42]  # 41 was satisfied, not included


def test_plan_file_round_trip_preserves_digest(planned, tmp_path):
    repo, baseline, head, plan = planned
    path = tmp_path / "plan.json"
    path.write_text(plan.to_json())
    loaded = load_plan(path)
    assert loaded.digest() == plan.digest()
    assert loaded.schema_version == 2
    assert [unit.sha for unit in loaded.units] == [unit.sha for unit in plan.units]
    assert loaded.units[0].kind == plan.units[0].kind
    assert loaded.units[0].subject == plan.units[0].subject
    assert loaded.attributions[head].milestone_ids == [42]
    assert loaded.stable_base == baseline
    assert loaded.include_milestones == [42]
    assert loaded.readiness["42"]["ready"] is True


def test_tampered_plan_file_is_refused(planned, tmp_path):
    repo, baseline, head, plan = planned
    path = tmp_path / "plan.json"
    path.write_text(plan.to_json())
    payload = json.loads(path.read_text())
    payload["selected_milestones"] = [43]  # tamper after the fact
    path.write_text(json.dumps(payload, indent=2, sort_keys=True))
    with pytest.raises(PlanError, match="digest"):
        load_plan(path)


def test_v1_plan_is_readable_but_stays_v1(planned, tmp_path):
    """A v1 file loads for inspection (schema_version 1); consumers refuse it."""
    repo, baseline, head, plan = planned
    payload = plan.canonical()
    payload["schema_version"] = 1
    payload.pop("dependencies")
    payload.pop("coupling_groups")
    payload.pop("readiness")
    payload.pop("satisfied_prerequisites")
    for unit in payload["units"]:
        unit.pop("flags")
        unit.pop("attribution_reason")
        unit.pop("attribution_flags")
    digest = plan.digest()  # NOT the v1 file's digest; recomputed below
    import hashlib

    stored_digest = hashlib.sha256(
        json.dumps(payload, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode()
    ).hexdigest()
    payload["digest"] = stored_digest
    path = tmp_path / "plan-v1.json"
    path.write_text(json.dumps(payload, indent=2, sort_keys=True) + "\n")
    loaded = load_plan(path)
    assert loaded.schema_version == 1
    assert loaded.digest_stored == stored_digest
    assert digest != stored_digest  # the forms genuinely differ
    assert [unit.sha for unit in loaded.units] == [head]


def test_unknown_schema_version_is_refused(planned, tmp_path):
    repo, baseline, head, plan = planned
    path = tmp_path / "plan.json"
    payload = plan.canonical()
    payload["schema_version"] = 3
    import hashlib

    payload["digest"] = hashlib.sha256(
        json.dumps(payload, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode()
    ).hexdigest()
    path.write_text(json.dumps(payload))
    with pytest.raises(PlanError, match="schema_version"):
        load_plan(path)


def test_loaded_plan_feeds_prepare(planned, tmp_path):
    """The full loop: write the plan, load it, prepare from the file alone."""
    repo, baseline, head, plan = planned
    path = tmp_path / "plan.json"
    path.write_text(plan.to_json())
    loaded = load_plan(path)
    result = prepare(loaded, repo, tmp_path / "worktree")
    assert len(result.mappings) == 1
    assert result.mappings[0].source_sha == head
    assert result.branch == f"promotion/{plan.digest()[:12]}"


def test_prepare_refuses_v1_plans(planned, tmp_path):
    """The plan table's promise: prepare/open-mr refuse v1 with a
    'regenerate' message (review 2026-12-06, Minor 5)."""
    import hashlib
    import json

    from release.prepare import prepare
    from release.promote import PromotionError

    repo, baseline, head, plan = planned
    payload = plan.canonical()
    payload["schema_version"] = 1
    for key in ("dependencies", "coupling_groups", "readiness", "satisfied_prerequisites"):
        payload.pop(key)
    for unit in payload["units"]:
        for key in ("flags", "attribution_reason", "attribution_flags", "bump", "bump_evidence"):
            unit.pop(key)
    payload["digest"] = hashlib.sha256(
        json.dumps(payload, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode()
    ).hexdigest()
    path = tmp_path / "plan-v1.json"
    path.write_text(json.dumps(payload, indent=2, sort_keys=True) + "\n")
    loaded = load_plan(path)
    with pytest.raises(PromotionError, match="regenerate"):
        prepare(loaded, repo, tmp_path / "worktree")
