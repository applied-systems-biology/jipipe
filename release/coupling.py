"""Milestone coupling and prerequisite closure (plan task 3.4).

Atomic coupling: milestones sharing an integration unit form one
release group (transitive, union-find). Directed prerequisites: a
milestone's description may carry a fenced YAML block declaring
depends_on_milestones; parsed with PyYAML safe_load only and validated
against a strict schema. Cycles are rejected after collapsing atomic
groups; a dependency inside one group is not a cycle.
"""

import re

import yaml

from release.units import ReleaseError


class DependencyError(ReleaseError):
    """Raised for invalid or cyclic release dependency declarations."""


def atomic_groups(attributions):
    """Connected components over milestones sharing a unit.

    attributions: iterable of Attribution, or a mapping sha -> Attribution
    (as produced by AttributionResolver.resolve_all). Returns a list of
    frozensets of milestone ids; singletons included.
    """
    if isinstance(attributions, dict):
        attributions = attributions.values()
    parent = {}

    def find(item):
        while parent[item] != item:
            parent[item] = parent[parent[item]]
            item = parent[item]
        return item

    def union(a, b):
        root_a, root_b = find(a), find(b)
        if root_a != root_b:
            parent[root_b] = root_a

    for attribution in attributions:
        milestones = attribution.milestone_ids
        if not milestones:
            continue
        for milestone in milestones:
            parent.setdefault(milestone, milestone)
        for milestone in milestones[1:]:
            union(milestones[0], milestone)

    groups = {}
    for milestone in parent:
        groups.setdefault(find(milestone), set()).add(milestone)
    return [frozenset(group) for group in groups.values()]


_FENCE_PATTERN = re.compile(r"```yaml\s*\n(.*?)```", re.DOTALL)
_PLAIN_FENCE_PATTERN = re.compile(r"```\s*\n(.*?)```", re.DOTALL)


def parse_depends_on_block(description):
    """Extract depends_on_milestones from a fenced yaml block, fail closed."""
    if not description:
        return []
    for match in _PLAIN_FENCE_PATTERN.finditer(description):
        body = match.group(1)
        if body.startswith("yaml\n") or "release_schema" not in body:
            continue
        if "release_schema" in body:
            raise DependencyError(
                "release block must be tagged ```yaml; an untagged fence "
                "declaring release_schema would be silently ignored"
            )
    declared = None
    for match in _FENCE_PATTERN.finditer(description):
        try:
            data = yaml.safe_load(match.group(1))
        except yaml.YAMLError as error:
            raise DependencyError(f"invalid yaml in release block: {error}") from error
        if not isinstance(data, dict):
            continue
        if "release_schema" not in data:
            if "depends_on_milestones" in data:
                raise DependencyError(
                    "release block declares depends_on_milestones without "
                    "release_schema: 1"
                )
            continue
        if data["release_schema"] != 1:
            raise DependencyError(
                f"unsupported release_schema {data['release_schema']!r} (expected 1)"
            )
        if declared is not None:
            raise DependencyError("multiple release blocks in one description")
        declared = data.get("depends_on_milestones", [])
    if declared is None:
        return []
    if not isinstance(declared, list):
        raise DependencyError(
            f"depends_on_milestones must be a list, got {type(declared).__name__}"
        )
    for entry in declared:
        if not isinstance(entry, int) or isinstance(entry, bool):
            raise DependencyError(
                f"depends_on_milestones entries must be integer milestone ids, "
                f"got {entry!r}"
            )
    return list(declared)


def prerequisite_closure(selected, depends, groups, published):
    """Compute the closure a release of `selected` milestones requires.

    Returns (include, satisfied): milestone ids that must be part of this
    release (their groups included) and ids already covered by a
    published stable release. Unknown ids and cross-group cycles fail
    closed.
    """
    group_of = {}
    for group in groups:
        for milestone in group:
            group_of[milestone] = group

    known = set(group_of)
    for source, targets in depends.items():
        known.add(source)
        known.update(targets)
    for source, targets in depends.items():
        for target in targets:
            if target not in group_of:
                raise DependencyError(
                    f"unknown milestone {target}: declared as a prerequisite of "
                    f"{source} but no such milestone exists"
                )

    # Cycle check over collapsed groups: an edge exists between two groups
    # if any member of one depends on a member of the other. Self-edges are
    # intra-group dependencies and not cycles.
    adjacency = {}
    for source, targets in depends.items():
        source_group = group_of[source]
        for target in targets:
            target_group = group_of[target]
            if target_group == source_group:
                continue
            adjacency.setdefault(source_group, set()).add(target_group)

    state = {}

    def visit(group, stack):
        status = state.get(group)
        if status == "done":
            return
        if status == "visiting":
            cycle = stack[stack.index(group):] + [group]
            names = " -> ".join(
                "+".join(str(member) for member in sorted(entry)) for entry in cycle
            )
            raise DependencyError(f"cycle in release dependencies: {names}")
        state[group] = "visiting"
        stack.append(group)
        for successor in sorted(adjacency.get(group, ()), key=sorted):
            visit(successor, stack)
        stack.pop()
        state[group] = "done"

    for group in sorted(groups, key=sorted):
        visit(group, [])

    include = set()
    satisfied = set()
    pending = [group_of[milestone] for milestone in selected if milestone in group_of]
    seen = set()
    while pending:
        group = pending.pop()
        if group in seen:
            continue
        seen.add(group)
        include.update(group)
        for milestone in group:
            for target in depends.get(milestone, ()):
                if target in published:
                    satisfied.add(target)
                    continue
                target_group = group_of[target]
                if target_group not in seen:
                    pending.append(target_group)
    return frozenset(include), frozenset(satisfied)
