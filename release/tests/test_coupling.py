"""Tests for milestone coupling and prerequisites (plan task 3.4).

Pure controller logic: union-find over multi-milestone units, the
fenced depends_on_milestones YAML block (PyYAML safe_load only), and
cycle-checked prerequisite closure. No git or API involved.
"""

import pytest

from release.attribution import Attribution
from release.coupling import (
    DependencyError,
    atomic_groups,
    parse_depends_on_block,
    prerequisite_closure,
)


def make_attribution(sha, milestone_ids):
    return Attribution(sha=sha, milestone_ids=list(milestone_ids))


def test_shared_unit_couples_two_milestones():
    attributions = {
        "u1": make_attribution("u1", [42]),
        "u2": make_attribution("u2", [45]),
        "u3": make_attribution("u3", [42, 45]),
        "u4": make_attribution("u4", [7]),
    }
    groups = atomic_groups(attributions)
    assert frozenset({42, 45}) in groups
    assert frozenset({7}) in groups
    assert len(groups) == 2


def test_coupling_is_transitive():
    attributions = {
        "u1": make_attribution("u1", [42, 45]),
        "u2": make_attribution("u2", [45, 99]),
        "u3": make_attribution("u3", [5]),
    }
    groups = atomic_groups(attributions)
    assert frozenset({42, 45, 99}) in groups
    assert len(groups) == 2


DEP_BLOCK = """
Some prose describing the milestone.

```yaml
release_schema: 1
depends_on_milestones:
  - 42
  - 45
```

More prose.
"""


def test_parse_depends_block_extracts_and_validates():
    assert parse_depends_on_block(DEP_BLOCK) == [42, 45]


def test_parse_depends_block_absent_returns_empty():
    assert parse_depends_on_block("Just prose, no block.") == []


def test_parse_depends_block_wrong_schema_fails_closed():
    block = DEP_BLOCK.replace("release_schema: 1", "release_schema: 2")
    with pytest.raises(DependencyError, match="release_schema"):
        parse_depends_on_block(block)


def test_parse_depends_block_missing_schema_fails_closed():
    block = "```yaml\ndepends_on_milestones:\n  - 42\n```"
    with pytest.raises(DependencyError, match="release_schema"):
        parse_depends_on_block(block)


def test_parse_depends_block_malformed_yaml_fails_closed():
    block = "```yaml\nrelease_schema: 1\ndepends_on_milestones: [42, 45\n```"
    with pytest.raises(DependencyError, match="yaml"):
        parse_depends_on_block(block)


def test_parse_depends_block_non_list_fails_closed():
    block = "```yaml\nrelease_schema: 1\ndepends_on_milestones: 42\n```"
    with pytest.raises(DependencyError, match="list"):
        parse_depends_on_block(block)


def test_parse_depends_block_non_integer_entry_fails_closed():
    block = "```yaml\nrelease_schema: 1\ndepends_on_milestones:\n  - stable-line\n```"
    with pytest.raises(DependencyError, match="integer"):
        parse_depends_on_block(block)


def test_plain_fence_with_release_block_fails_closed():
    """M6: a release block in an untagged fence must not silently drop."""
    block = "```\nrelease_schema: 1\ndepends_on_milestones:\n  - 42\n```"
    with pytest.raises(DependencyError, match="```yaml"):
        parse_depends_on_block("prose\n\n" + block + "\n")


def test_selected_milestone_without_group_contributes_nothing():
    """Pinned behavior (I3): prerequisite_closure tolerates a selected
    milestone that has no coupling group (an empty milestone is
    plannable); the planner owns the typo guard."""
    include, satisfied = prerequisite_closure(
        selected=[7],
        depends={},
        groups=[frozenset({42})],
        published=set(),
    )
    assert include == frozenset()
    assert satisfied == frozenset()


def test_unknown_prerequisite_fails_closed():
    with pytest.raises(DependencyError, match="unknown milestone"):
        prerequisite_closure(
            selected=[42],
            depends={42: [999]},
            groups=[frozenset({42})],
            published=set(),
        )


def test_cycle_across_groups_fails_closed():
    with pytest.raises(DependencyError, match="cycle"):
        prerequisite_closure(
            selected=[42],
            depends={42: [45], 45: [42]},
            groups=[frozenset({42}), frozenset({45})],
            published=set(),
        )


def test_intra_group_dependency_is_not_a_cycle():
    # 42 and 45 are atomically coupled; 42 depending on 45 is fine.
    include, satisfied = prerequisite_closure(
        selected=[42],
        depends={42: [45]},
        groups=[frozenset({42, 45})],
        published=set(),
    )
    assert include == frozenset({42, 45})
    assert satisfied == frozenset()


def test_closure_includes_coupled_members_and_unpublished_deps():
    include, satisfied = prerequisite_closure(
        selected=[42],
        depends={42: [99]},
        groups=[frozenset({42, 45}), frozenset({99})],
        published=set(),
    )
    assert include == frozenset({42, 45, 99})
    assert satisfied == frozenset()


def test_published_prerequisite_is_satisfied_not_included():
    include, satisfied = prerequisite_closure(
        selected=[42],
        depends={42: [99]},
        groups=[frozenset({42, 45}), frozenset({99})],
        published={99},
    )
    assert include == frozenset({42, 45})
    assert satisfied == frozenset({99})


def test_closure_follows_chains():
    include, _ = prerequisite_closure(
        selected=[42],
        depends={42: [45], 45: [7]},
        groups=[frozenset({42}), frozenset({45}), frozenset({7})],
        published=set(),
    )
    assert include == frozenset({42, 45, 7})
