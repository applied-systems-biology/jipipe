"""Version-only unit exclusion (Phase 6 task 6.1, design 3.2).

Master's per-MR version reconciler commits POM base version lines only.
Those commits are controller artifacts of master's own versioning: the
promotion must not replay them into stable (the promotion MR normalizes
stable's POM itself). A version-only unit is one whose net delta touches
only pom.xml files and only -SNAPSHOT project version lines.
"""

from release.planner import ReleasePlanner
from release.tests.conftest import commit_file, nobump_mr_provider

POM = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
    <modelVersion>4.0.0</modelVersion>
    <groupId>org.hkijena</groupId>
    <artifactId>pom-jipipe</artifactId>
    <version>{version}</version>
</project>
"""


def make_planner(repo):
    return ReleasePlanner(
        repo,
        mr_provider=nobump_mr_provider(),
        milestone_descriptions={42: "test milestone"},
        readiness=lambda milestone_id: (True, "test: ready"),
    )


def test_version_only_commit_is_excluded_from_plans(repo_factory):
    repo = repo_factory()
    baseline = commit_file(repo, "pom.xml", POM.format(version="6.0.0-SNAPSHOT"), "baseline")
    commit_file(repo, "one.txt", "1", "work\n\nMilestone-ID: 42")
    # the reconciler-style bot commit: pom.xml version lines only, no trailers
    bump = commit_file(repo, "pom.xml", POM.format(version="6.1.0-SNAPSHOT"), "version reconciled")
    head = commit_file(repo, "two.txt", "2", "more work\n\nMilestone-ID: 42")
    planner = make_planner(repo)
    plan = planner.plan([42], baseline, head)
    assert plan.blocked is False
    assert bump not in [unit.sha for unit in plan.units]
    assert "version-only" in plan.excluded[bump]


def test_pom_commit_with_content_change_is_not_version_only(repo_factory):
    """A pom.xml change beyond -SNAPSHOT version lines is real work: it must
    stay subject to attribution, never silently excluded."""
    repo = repo_factory()
    baseline = commit_file(repo, "pom.xml", POM.format(version="6.0.0-SNAPSHOT"), "baseline")
    content = POM.format(version="6.0.0-SNAPSHOT").replace(
        "</project>", "    <name>renamed</name>\n</project>"
    )
    changed = commit_file(repo, "pom.xml", content, "rename project\n\nMilestone-ID: 42")
    planner = make_planner(repo)
    plan = planner.plan([42], baseline, changed)
    assert changed not in plan.excluded  # attributed normally, not excluded
    assert [unit.sha for unit in plan.units] == [changed]


def test_release_dependency_version_bump_is_not_version_only(repo_factory):
    """A plain (non-SNAPSHOT) dependency version line is content: the commit
    stays attributed and selectable, not silently excluded."""
    repo = repo_factory()
    baseline = commit_file(repo, "pom.xml", POM.format(version="6.0.0-SNAPSHOT"), "baseline")
    content = POM.format(version="6.0.0-SNAPSHOT").replace(
        "</project>",
        "    <dependencies><dependency><groupId>junit</groupId>"
        "<artifactId>junit</artifactId><version>4.14</version></dependency></dependencies>\n</project>",
    )
    changed = commit_file(repo, "pom.xml", content, "bump junit\n\nMilestone-ID: 42")
    planner = make_planner(repo)
    plan = planner.plan([42], baseline, changed)
    assert changed not in plan.excluded
