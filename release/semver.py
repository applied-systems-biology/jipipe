"""Semver arithmetic and marker mapping (Phase 6 task 6.4, design 3.1).

The POM base version carries x.y; z is always the publication pipeline's
IID and is never committed. Bumps replay in first-parent order so a
promotion mirrors the order master advanced in.
"""

MARKER_TO_BUMP = {
    "semver::major": "major",
    "semver::minor": "minor",
    "semver::nobump": "none",
    # alias: the instance carried semver::none before the nobump ruling
    # (Phase 5, 2026-12-05); both mean 'no bump'
    "semver::none": "none",
}

BUMP_ORDER = ("none", "minor", "major")


def advance_xy(xy, bump):
    """Advance an x.y base by one bump; major resets minor to zero."""
    if bump not in BUMP_ORDER:
        raise ValueError(f"invalid bump {bump!r} (allowed: {', '.join(BUMP_ORDER)})")
    major, _, minor = xy.partition(".")
    if not major.isdigit() or not minor.isdigit():
        raise ValueError(f"not an x.y base version: {xy!r}")
    if bump == "major":
        return f"{int(major) + 1}.0"
    if bump == "minor":
        return f"{major}.{int(minor) + 1}"
    return xy
