"""POM base version reading and normalization (Phase 6, design 3.2.6).

The promotion MR carries the stable-side classification into stable's POM
base version as part of the final promotion commit: the project version
token (<version>X.Y.0-SNAPSHOT</version>) is rewritten in every pom.xml
that declares it (root project versions, module versions, parent
references, and internal dependencies on the same version string - they
must move together). The IID is never written to a POM.
"""

import re
import xml.etree.ElementTree as ET
from pathlib import Path

from release.units import ReleaseError

_MAVEN_NS = "http://maven.apache.org/POM/4.0.0"

_XY_PATTERN = re.compile(r"^(\d+)\.(\d+)\.")
_QUALIFIER_PATTERN = re.compile(r"^\d+\.\d+\.\d+(.*)$")


def project_version_from_pom_text(text):
    """The project version from a root pom.xml's <project><version>."""
    try:
        root = ET.fromstring(text)
    except ET.ParseError as error:
        raise ReleaseError(f"cannot parse pom.xml: {error}") from error
    element = root.find(f"{{{_MAVEN_NS}}}version")
    if element is None or not (element.text or "").strip():
        raise ReleaseError("root pom.xml declares no project version")
    return element.text.strip()


def read_project_version(repo_path):
    """The project version of the checkout's root POM."""
    pom = Path(repo_path) / "pom.xml"
    if not pom.is_file():
        raise ReleaseError(f"{pom} does not exist")
    return project_version_from_pom_text(pom.read_text())


def base_xy(version):
    """The x.y base of a project version (6.0.0-SNAPSHOT -> 6.0)."""
    match = _XY_PATTERN.match(version)
    if not match:
        raise ReleaseError(f"cannot derive the x.y base from version {version!r}")
    return f"{match.group(1)}.{match.group(2)}"


def normalized_version(version, new_xy):
    """The project version with its x.y replaced (keeps the qualifier)."""
    match = _QUALIFIER_PATTERN.match(version)
    if not match:
        raise ReleaseError(f"cannot rewrite project version {version!r}")
    return f"{new_xy}.0{match.group(1)}"


def normalize_pom_versions(repo_path, old_version, new_version):
    """Rewrite the project version token in every pom.xml under repo_path;
    returns the changed paths relative to repo_path."""
    old_token = f"<version>{old_version}</version>"
    new_token = f"<version>{new_version}</version>"
    changed = []
    for pom in sorted(Path(repo_path).rglob("pom.xml")):
        text = pom.read_text()
        if old_token in text:
            pom.write_text(text.replace(old_token, new_token))
            changed.append(str(pom.relative_to(repo_path)))
    return changed
