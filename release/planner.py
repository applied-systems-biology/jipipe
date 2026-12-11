"""Release status and plan construction (plan task 3.5, brief 5.1).

Read-only: status and plan never mutate remote refs or metadata. The
planner enumerates first-parent units, resolves attribution, excludes
ledger-promoted and explicitly master-only units, couples milestones
that share units (plus revert pairs), expands prerequisite closures,
and either emits an immutable digested plan or a blocked plan with
reasons. A plan is only valid when every included unit is attributed,
every included milestone is ready, and no unit carries an unresolved
review flag.
"""

import hashlib
import json
from dataclasses import dataclass, field

from release.attribution import AttributionResolver
from release.coupling import (
    DependencyError,
    atomic_groups,
    parse_depends_on_block,
    prerequisite_closure,
)
from release.ledger import IntegrationLedger, LedgerState
from release.pi import PiError, resolve_classified_bump
from release.semver import MARKER_TO_BUMP
from release.units import (
    ReleaseError,
    UnitEnumerator,
    is_version_only_commit,
)

_BLOCKING_UNIT_FLAGS = (
    "octopus",
    "parent1-not-mainline",
    "mr-targets-other-branch",
    "unresolvable-revert-reference",
)
_BLOCKING_ATTRIBUTION_FLAGS = (
    "unattributed",
    "master-only-requires-reason",
    "independent-fix-requires-issue",
    "conflicting-semver-markers",
)


@dataclass
class StatusReport:
    baseline: str
    head: str
    units: list = field(default_factory=list)
    attributions: dict = field(default_factory=dict)
    groups: list = field(default_factory=list)
    promoted_source_shas: set = field(default_factory=set)
    blocked: dict = field(default_factory=dict)  # sha -> reasons
    excluded: dict = field(default_factory=dict)  # sha -> reason


@dataclass
class Plan:
    baseline: str
    head: str
    stable_base: str
    selected_milestones: list
    include_milestones: list
    units: list
    attributions: dict
    excluded: dict
    blocked: bool
    reasons: list
    # Phase 6 (review M8): schema 2 carries the evidence v1 discarded.
    # digest_stored is set only by planfile.load_plan; a planner-built plan
    # is current by construction.
    schema_version: int = 2
    digest_stored: str = None
    dependencies: dict = field(default_factory=dict)
    coupling_groups: list = field(default_factory=list)
    readiness: dict = field(default_factory=dict)
    satisfied_prerequisites: list = field(default_factory=list)
    # per-unit semver bumps (sha -> "none"|"minor"|"major"|None) and their
    # evidence; None means the unit is unclassified (the plan is blocked)
    bumps: dict = field(default_factory=dict)
    bump_evidence: dict = field(default_factory=dict)

    def canonical(self):
        return {
            "schema_version": 2,
            "baseline_sha": self.baseline,
            "head_sha": self.head,
            "stable_base_sha": self.stable_base,
            "selected_milestones": sorted(self.selected_milestones),
            "milestone_ids": sorted(self.include_milestones),
            "units": [
                {
                    "source_sha": unit.sha,
                    "kind": unit.kind,
                    "mainline": 1 if unit.parents else 0,
                    "order": unit.order,
                    "subject": unit.subject,
                    "mr_iids": sorted(unit.mr_iids),
                    "milestone_ids": sorted(self.attributions[unit.sha].milestone_ids),
                    "issue_iids": sorted(self.attributions[unit.sha].issue_iids),
                    "release_class": self.attributions[unit.sha].release_class,
                    "revert_of": unit.revert_of,
                    "flags": sorted(unit.flags),
                    "attribution_reason": self.attributions[unit.sha].reason,
                    "attribution_flags": sorted(self.attributions[unit.sha].flags),
                    "bump": self.bumps.get(unit.sha),
                    "bump_evidence": self.bump_evidence.get(unit.sha),
                }
                for unit in self.units
            ],
            "dependencies": {
                str(milestone): sorted(deps)
                for milestone, deps in sorted(
                    self.dependencies.items(), key=lambda item: str(item[0])
                )
            },
            "coupling_groups": sorted(
                sorted(group) for group in self.coupling_groups
            ),
            "readiness": {
                str(milestone): dict(self.readiness[milestone])
                for milestone in sorted(self.readiness, key=str)
            },
            "satisfied_prerequisites": sorted(self.satisfied_prerequisites),
            "excluded": {sha: reason for sha, reason in sorted(self.excluded.items())},
            "reasons": sorted(self.reasons),
            "blocked": self.blocked,
        }

    def digest(self):
        canonical = json.dumps(
            self.canonical(), sort_keys=True, separators=(",", ":"), ensure_ascii=False
        )
        return hashlib.sha256(canonical.encode("utf-8")).hexdigest()

    def to_json(self):
        payload = self.canonical()
        payload["digest"] = self.digest()
        return json.dumps(payload, indent=2, sort_keys=True, ensure_ascii=False) + "\n"


class ReleasePlanner:
    def __init__(
        self,
        repo,
        mr_provider=None,
        milestone_descriptions=None,
        readiness=None,
        ledger_dir=None,
        published_milestones=None,
        mainline_branch="master",
        decision_dir=None,
        preloaded_ledger=None,
    ):
        self.repo = str(repo)
        self.enumerator = UnitEnumerator(
            self.repo, mr_provider=mr_provider, mainline_branch=mainline_branch
        )
        self.resolver = AttributionResolver(
            self.repo, mr_provider=mr_provider, mainline_branch=mainline_branch
        )
        self.milestone_descriptions = dict(milestone_descriptions or {})
        self.readiness = readiness or (lambda milestone_id: (False, "no readiness source"))
        self.ledger_dir = ledger_dir
        self.published_milestones = set(published_milestones or ())
        self.decision_dir = decision_dir
        # the promotion ledger lives on STABLE; the CLI loads it from the
        # pinned stable ref and hands it in preloaded (rehearsal finding
        # 2026-12-06: the working-tree copy does not exist for promotions)
        self.preloaded_ledger = preloaded_ledger

    def status(self, baseline, head):
        units = self.enumerator.enumerate(baseline, head)
        attributions = {}
        for unit in units:
            attributions[unit.sha] = self.resolver.resolve_unit(unit)
        # A revert commit does not copy the original's trailers; it
        # deterministically inherits the reverted unit's attribution so the
        # pair shares one milestone scope (brief 5.1: keep reverts with
        # their originals).
        sha_to_unit = {unit.sha: unit for unit in units}
        for unit in units:
            attribution = attributions[unit.sha]
            if "unattributed" not in attribution.flags or not unit.revert_of:
                continue
            original_attribution = attributions.get(unit.revert_of)
            if original_attribution is None:
                continue
            if not original_attribution.milestone_ids and not original_attribution.release_class:
                continue
            attribution.milestone_ids = list(original_attribution.milestone_ids)
            attribution.issue_iids = list(original_attribution.issue_iids)
            attribution.release_class = original_attribution.release_class
            attribution.reason = original_attribution.reason
            attribution.flags.remove("unattributed")
            attribution.flags.append("attribution-inherited-from-revert")
        ledger = (
            self.preloaded_ledger
            if self.preloaded_ledger is not None
            else (
                IntegrationLedger.load(self.ledger_dir)
                if self.ledger_dir
                else LedgerState()
            )
        )
        report = StatusReport(
            baseline=baseline,
            head=head,
            units=units,
            attributions=attributions,
            groups=atomic_groups(attributions),
            promoted_source_shas=set(ledger.promoted_source_shas),
        )
        self._classify_units(report, units)
        return report

    def _classify_units(self, report, units):
        for unit in units:
            if unit.sha in report.promoted_source_shas:
                report.excluded[unit.sha] = "already promoted (ledger)"
                continue
            if is_version_only_commit(self.repo, unit):
                # design 3.2: master's version reconciler bot commits never
                # enter a promotion; stable normalizes its own POM.
                report.excluded[unit.sha] = "version-only (reconciler bot commit)"
                continue
            attribution = report.attributions[unit.sha]
            if attribution.release_class == "master-only":
                if attribution.milestone_ids:
                    # mixed master-only/releasable unit: must never enter
                    # stable silently; block for reviewed handling (brief 12)
                    report.blocked[unit.sha] = ["master-only-unit-with-milestones"]
                else:
                    report.excluded[unit.sha] = "master-only"
                continue
            reasons = [
                flag
                for flag in _BLOCKING_UNIT_FLAGS + _BLOCKING_ATTRIBUTION_FLAGS
                if flag in unit.flags or flag in attribution.flags
            ]
            if reasons:
                report.blocked[unit.sha] = reasons

    def plan(self, selected_milestones, baseline, head, stable_base=None, fix_issues=()):
        report = self.status(baseline, head)
        selected_milestones = sorted(set(selected_milestones))
        fix_issues = set(fix_issues)

        candidates = [
            unit
            for unit in report.units
            if unit.sha not in report.excluded and unit.sha not in report.blocked
        ]
        candidate_attributions = [report.attributions[unit.sha] for unit in candidates]
        candidate_milestones = {
            unit.sha: set(report.attributions[unit.sha].milestone_ids)
            for unit in candidates
        }

        # Atomic coupling over selectable units only: a master-only unit
        # sharing two milestones must not couple them.
        groups = list(atomic_groups(candidate_attributions))

        # Revert pairing: an unpromoted original and its revert must be
        # selected together, so their milestones union into one group.
        revert_pairs = [
            (unit.revert_of, unit.sha)
            for unit in candidates
            if unit.revert_of and unit.revert_of in candidate_milestones
        ]
        if revert_pairs:
            groups = _merge_groups(groups, revert_pairs, candidate_milestones)

        # M1 / brief 5.1.3: a revert that declares a different milestone than
        # the unit it reverts couples the two but requires explicit review.
        review_reasons = []
        for original, revert in revert_pairs:
            original_milestones = candidate_milestones.get(original, set())
            revert_attribution = report.attributions[revert]
            if (
                revert_attribution.release_class is None
                and "attribution-inherited-from-revert" not in revert_attribution.flags
                and set(revert_attribution.milestone_ids) - original_milestones
            ):
                review_reasons.append(
                    f"cross-milestone revert {revert[:12]} of {original[:12]} "
                    f"(declares {sorted(revert_attribution.milestone_ids)}, original "
                    f"is in {sorted(original_milestones)}): requires explicit review"
                )

        # M5: a unit's milestone absent from a non-empty milestone record
        # source (closed or deleted) must not silently lose its dependency
        # declarations. Scoped to candidates: ledger-promoted units are not
        # part of this promotion, so their milestone records are irrelevant
        # (a promotion closes its milestone at publish; without the scoping
        # every later plan from the same baseline crashed on the promoted
        # units - caught live on 2026-12-11, milestone 32 promotion).
        if self.milestone_descriptions:
            for unit in candidates:
                for milestone in report.attributions[unit.sha].milestone_ids:
                    if milestone not in self.milestone_descriptions:
                        raise ReleaseError(
                            f"unit {unit.sha[:12]} belongs to milestone {milestone}, "
                            "which is absent from the milestone record source (closed "
                            "or deleted); its dependency declarations cannot be trusted"
                        )

        depends = {}
        for milestones in candidate_milestones.values():
            for milestone in milestones:
                if milestone in depends:
                    continue
                description = self.milestone_descriptions.get(milestone, "")
                if description:
                    depends[milestone] = parse_depends_on_block(description)

        # Typo guard: a selected milestone id must be known from real
        # evidence - any unit's attribution (candidates and blocked units
        # alike prove a milestone exists), declared dependencies, or the
        # milestone records the caller provided.
        known = set(self.milestone_descriptions) | set(depends)
        for attribution in report.attributions.values():
            known.update(attribution.milestone_ids)
        for milestone in selected_milestones:
            if milestone not in known:
                raise DependencyError(
                    f"unknown selected milestone {milestone}: no units, no "
                    "dependency declaration, no milestone record"
                )

        # A selected milestone with no selectable units contributes nothing
        # (an empty milestone is plannable).
        group_milestones = set()
        for group in groups:
            group_milestones.update(group)
        include, satisfied = prerequisite_closure(
            selected=[
                milestone for milestone in selected_milestones if milestone in group_milestones
            ],
            depends=depends,
            groups=groups,
            published=self.published_milestones,
        )
        # Phase 6 (M8): the plan carries its dependency, coupling, readiness
        # and satisfied-prerequisite evidence instead of discarding it.
        plan_dependencies = {
            milestone: list(depends.get(milestone, ()))
            for milestone in sorted(include)
            if milestone in depends
        }
        plan_groups = sorted(
            (group for group in groups if group & include), key=sorted
        )
        plan_readiness = {}

        selected_units = []
        excluded = dict(report.excluded)
        for unit in candidates:
            attribution = report.attributions[unit.sha]
            milestones = candidate_milestones[unit.sha]
            if milestones & include:
                selected_units.append(unit)
            elif attribution.release_class == "independent-fix" and set(
                attribution.issue_iids
            ) & fix_issues:
                selected_units.append(unit)
            elif attribution.release_class == "independent-fix":
                excluded[unit.sha] = "independent fix not selected"
            elif not milestones:
                pass  # unattributed units never reach here; they are blocked below
            else:
                excluded[unit.sha] = (
                    f"milestones {sorted(milestones)} not part of this release"
                )

        reasons = []
        selected_set = set(selected_milestones)
        for unit in report.units:
            if unit.sha in report.excluded:
                continue
            unit_reasons = report.blocked.get(unit.sha)
            if not unit_reasons:
                continue
            milestones = set(report.attributions[unit.sha].milestone_ids)
            # A blocked unit must surface in the plan whenever its milestone
            # is included OR explicitly selected - otherwise a milestone
            # whose only units are blocked would silently produce an empty
            # READY plan (review C1).
            if not milestones or milestones & (include | selected_set):
                reasons.append(f"unit {unit.sha[:12]} blocked: {', '.join(unit_reasons)}")
            else:
                excluded[unit.sha] = f"blocked out of scope: {', '.join(unit_reasons)}"

        # Phase 6 (design 3.2.6): resolve each included unit's semver bump -
        # marker first, then a recorded Pi decision or override; with
        # neither, the plan blocks instead of guessing (brief 7).
        bumps = {}
        bump_evidence = {}
        for unit in selected_units:
            attribution = report.attributions[unit.sha]
            if attribution.semver_marker:
                bumps[unit.sha] = MARKER_TO_BUMP[attribution.semver_marker]
                bump_evidence[unit.sha] = f"marker {attribution.semver_marker}"
                continue
            if self.decision_dir:
                try:
                    bump, evidence = resolve_classified_bump(self.decision_dir, unit.sha)
                except PiError as error:
                    raise ReleaseError(
                        f"classification for unit {unit.sha[:12]} failed closed: {error}"
                    )
                if bump is not None:
                    bumps[unit.sha] = bump
                    bump_evidence[unit.sha] = evidence
                    continue
            bumps[unit.sha] = None
            reasons.append(
                f"unit {unit.sha[:12]} classification required: no semver marker "
                "on its MRs and no recorded Pi decision or override "
                f"({unit.subject})"
            )

        for milestone in sorted(include):
            ready, evidence = self.readiness(milestone)
            plan_readiness[milestone] = {"ready": ready, "evidence": evidence}
            if not ready:
                reasons.append(f"milestone {milestone} not ready: {evidence}")
        reasons.extend(review_reasons)
        blocked = bool(reasons)

        return Plan(
            baseline=report.baseline,
            head=report.head,
            stable_base=stable_base,
            selected_milestones=selected_milestones,
            include_milestones=sorted(include),
            units=selected_units,
            attributions=report.attributions,
            excluded=excluded,
            blocked=blocked,
            reasons=reasons,
            dependencies=plan_dependencies,
            coupling_groups=plan_groups,
            readiness=plan_readiness,
            satisfied_prerequisites=sorted(satisfied),
            bumps=bumps,
            bump_evidence=bump_evidence,
        )


def _merge_groups(groups, pairs, unit_milestones):
    """Union coupling groups that revert pairs connect."""
    milestone_parent = {}

    def find(milestone):
        while milestone_parent[milestone] != milestone:
            milestone_parent[milestone] = milestone_parent[milestone_parent[milestone]]
            milestone = milestone_parent[milestone]
        return milestone

    def union(a, b):
        root_a, root_b = find(a), find(b)
        if root_a != root_b:
            milestone_parent[root_b] = root_a

    for group in groups:
        members = list(group)
        for member in members:
            milestone_parent.setdefault(member, member)
        for member in members[1:]:
            union(members[0], member)

    for original, revert in pairs:
        pool = set(unit_milestones.get(original, ())) | set(
            unit_milestones.get(revert, ())
        )
        members = list(pool)
        if not members:
            continue
        for member in members:
            milestone_parent.setdefault(member, member)
        for member in members[1:]:
            union(members[0], member)

    merged = {}
    for group in groups:
        merged.setdefault(find(sorted(group)[0]), set()).update(group)
    return [frozenset(members) for members in merged.values()]
