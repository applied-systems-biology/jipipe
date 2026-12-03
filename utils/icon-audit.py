#!/usr/bin/env python3
"""Icon reference audit for JIPipe (work item #1428).

Replaces the round-7 icon de-duplication sweep's controller-local script
(which lived in /tmp and was never committed): same static-icon surface,
plus the gap that round-7 missed, the JButton surface, i.e. buttons whose
icon is set programmatically instead of by a static literal.

Scans Java sources under the given roots (single pass over the tree) for:

1. Static icon references: <recv>.getIcon<NN>("path.png") call sites, where
   <recv> is a RESOURCES member (JIPipe.RESOURCES, *Plugin.RESOURCES, or the
   inherited unqualified form). Grouped by icon path.
2. JButton coverage (the round-7 gap): every new JButton(...) construction,
   every setIcon / setSelectedIcon / setDisabledIcon call on a JButton-typed
   target (statically known from a local declaration in the same file), and
   every UIUtils JButton factory call with an icon parameter. The icon
   expression is reported verbatim: literal getIcon<NN>("...") arguments are
   resolved to the icon path, anything else is flagged DYNAMIC.

Report (stdout, or --output FILE): per icon path the use-site list
(file:line + enclosing method + action context when one is visible) and its
use count, a conflict-candidate section, and a DYNAMIC section listing the
JButton sites whose icon expression is not a resolvable literal. In the
per-icon detail, a static ref and a JButton entry at the same file:line are
one site and are printed once, with the (more informative) JButton entry
taking precedence; the count still shows the raw entry count.

Conflict heuristic (documented, simple on purpose): each use site carries
an action context, read from the site's own button-text argument, or from
the text/tooltip argument of its UIUtils factory call; where neither exists,
a fallback scan takes the nearest string literal within two lines
above/below. A string literal is not a label when it equals the icon path
of the site or looks like an image resource path at all (".../x.png"); such
literals are icon arguments of their own calls and are skipped. For each
icon with more than one use site, the sites' (method name, action context)
pairs are compared, and icons whose sites carry two or more distinct pairs
are listed as conflict candidates. The heuristic surfaces candidates for a
human or controller pass; it does not classify same-function reuse from
different-function conflicts perfectly, and it is expected to over-flag
shared utility icons (help, close, edit, checkmark). Do not treat the
candidate list as a fix list.

Known limits:
- Static analysis only. Icons are attributed to JButton sites that are
  statically visible in one file: new JButton(...) calls, UIUtils factory
  calls, and setIcon calls on identifiers declared as JButton in the same
  file. Cross-method, cross-file, reflection-driven, and chained-receiver
  icon assignment is not followed; a setIcon whose target type cannot be
  established locally is skipped (it is not reported at all). setIcon calls
  on non-JButton components (JLabel, JMenuItem, ...) are not part of the
  JButton report; their literals are counted in the static surface.
- The UIUtils factory list is an inventory of JButton factory methods
  (checked against org.hkijena.jipipe.utils.UIUtils); a new factory that
  passes an Icon parameter must be added to UIUTILS_BUTTON_FACTORIES.
- Surrounding method names are found by regex on the enclosing method
  signature line; unusual declarations (interface bodies, multi-line
  annotations) may be mis-attributed.
- Test sources (src/test/java) are excluded by the default roots; pass
  --roots explicitly to include them.

Round-7 context: that sweep counted 3,225 static icon refs in 4,811 Java
files and 420 icons used more than once, then classified them by hand. The
numbers here will not match exactly (different tree state, and the JButton
surface is new); this script exists to keep the audit reproducible.

Deterministic: files are visited in sorted order, use sites are emitted in
(file, line, column) order, icon paths and conflict candidates in sorted
order. Report-only: the script never writes or modifies any file; the report
is written to a file only behind an explicit --output flag, off by default.

Usage (the default run works from any current directory: default roots are
resolved against the repository this script lives in; explicit --roots paths
are relative to the current directory or absolute):

    python3 utils/icon-audit.py
    python3 utils/icon-audit.py --help
    python3 utils/icon-audit.py --roots jipipe-core/src/main/java
    python3 utils/icon-audit.py --output /tmp/icon-audit.txt
"""

from __future__ import annotations

import argparse
import os
import re
import sys

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

DEFAULT_ROOTS = [
    "jipipe-core/src/main/java",
    "jipipe-launcher/src/main/java",
]


def _module_java_roots():
    """Java source roots of the plugin and contrib Maven modules (main only).

    Mirrors the <module> list of the root pom without parsing it: every
    plugins/* and contrib/* directory that contains src/main/java. Sorted for
    a stable order.
    """
    roots = []
    for base in ("plugins", "contrib"):
        base_dir = os.path.join(REPO_ROOT, base)
        if not os.path.isdir(base_dir):
            continue
        for entry in sorted(os.listdir(base_dir)):
            root = os.path.join(base_dir, entry, "src", "main", "java")
            if os.path.isdir(root):
                roots.append(os.path.join(base, entry, "src", "main", "java"))
    return roots


DEFAULT_ROOTS += _module_java_roots()

# <recv>.getIcon<NN>("literal") where <recv> is a RESOURCES member. The
# receiver is JIPipe.RESOURCES, *Plugin.RESOURCES (the plugins' own copies),
# or the inherited unqualified RESOURCES (JIPipeDefaultJavaPlugin declares a
# protected RESOURCES field, so plugin register() bodies write bare
# RESOURCES.getIcon16(...)).
ICON_REF_RE = re.compile(
    r"\b(?:(?:[A-Z][A-Za-z0-9_]*Plugin\.)?JIPipe\.)?RESOURCES\b"
    r"\s*\.\s*getIcon(?P<size>\d*)\s*\(\s*(?P<arg>\"[^\"]*\")"
)

NEW_JBUTTON_RE = re.compile(r"\bnew\s+JButton\s*\(")
SET_ICON_RE = re.compile(
    r"\b(?P<recv>[A-Za-z_][A-Za-z0-9_.\[\]]*)\s*\.\s*"
    r"set(?P<variant>Selected|Disabled)?Icon\s*\("
)
DECL_JBUTTON_RE = re.compile(r"\bJButton\s+(?P<name>[A-Za-z_][A-Za-z0-9_]*)\s*[=;]")

# UIUtils factory methods that build a JButton and take an Icon parameter.
# name -> (icon parameter position, label parameter position or None),
# 0-based among the parameters. The label parameter (button text or
# tooltip) is the primary action-context source for the conflict
# heuristic; the adjacent-literal scan is the fallback.
UIUTILS_BUTTON_FACTORIES = {
    "createButton": (1, 0),          # text; the tooltip-variant keeps text at 0
    "createFlatButton": (1, 0),
    "createStandardButton": (1, 0),
    "createLeftAlignedButton": (1, 0),
    "createParameterButton": (1, 0),
    "createParameterIconButton": (0, 1),
    "createPrimaryParameterButton": (1, 0),
    "createIconOnlyButton": (1, 0),  # the text parameter is the tooltip
}
UIUTILS_FACTORY_RE = re.compile(
    r"\bUIUtils\s*\.\s*(?P<name>create[A-Za-z]+)\s*\("
)

# Method signature: access modifier, optional static/final/synchronized,
# optional return type (including the constructor case of no return type,
# where the name starts with a capital and the "(" follows directly), then
# the name and "(".
METHOD_SIG_RE = re.compile(
    r"^\s*(?:public|private|protected)\s+(?:static\s+|final\s+|synchronized\s+)*"
    r"(?:<[^>]*>\s+)?(?:[\w\[\],.<>\s?]+\s+)?(?P<name>[A-Za-z_][A-Za-z0-9_]*)\s*\("
)
STRING_LIT_RE = re.compile(r"\"((?:[^\"\\]|\\.)*)\"")
# A string literal that is an image resource path ("actions/foo.png"): an
# icon argument, never a label.
IMAGE_PATH_LIT_RE = re.compile(r"^[A-Za-z0-9_./-]+\.(?:png|gif|jpe?g|svg|bmp)$",
                               re.IGNORECASE)


def strip_java_comments(text: str, blank_strings: bool):
    """Blank out comments (and optionally string/char literal contents).

    Returns a string of the same length: comment characters, and (when
    blank_strings) the contents between literal quotes, become spaces, so
    every index and line offset in the result maps 1:1 onto the original
    source. The quote characters themselves stay, so a string literal is
    visible as its shape ("..." with blanked interior) and literal
    arguments are distinguishable from expression arguments. Two variants:

    - blank_strings=True: structure view. Comment-free and literal-interior-
      free, so paren matching, receiver typing, and signature detection
      cannot be fooled by text inside comments or string contents.
    - blank_strings=False: literal view. Only comments are blanked, so
      string contents (icon paths, labels) are visible for extraction while
      comments still cannot create false matches.

    Both modes consume string and char literal interiors (and text blocks)
    character by character; only the structure view blanks them. Consuming,
    rather than stopping at the opening quote, is what keeps comment markers
    that appear inside a literal ("https://...", "*.csv/*.xlsx") from being
    treated as real comment starts and desyncing the scanner. Text blocks
    (triple-quoted, containing quotes and newlines) are blanked in the
    structure view as a whole and skipped in the literal view.
    """
    out = list(text)
    i, n = 0, len(text)
    while i < n:
        c = text[i]
        if c == "/" and i + 1 < n and text[i + 1] == "/":
            j = text.find("\n", i)
            if j == -1:
                j = n
            for k in range(i, j):
                out[k] = " "
            i = j
        elif c == "/" and i + 1 < n and text[i + 1] == "*":
            j = text.find("*/", i + 2)
            if j == -1:
                end = n
            else:
                end = j + 2
            for k in range(i, end):
                if text[k] != "\n":
                    out[k] = " "
            i = end
        elif c == '"' or c == "'":
            if c == '"' and text[i:i + 3] == '"""':
                # Java text block: consume the whole block (or end of file
                # if unterminated) so that comment markers and quotes inside
                # it can never fire. Structure view: blank the block,
                # keeping newlines so line structure survives. Literal view:
                # skip it (it is never read back for icon arguments).
                j = text.find('"""', i + 3)
                end = n if j == -1 else j + 3
                if blank_strings:
                    for k in range(i, end):
                        if text[k] != "\n":
                            out[k] = " "
                i = end
                continue
            quote = c
            i += 1  # the opening quote stays, so literal shape is visible
            while i < n:
                ch = text[i]
                if ch == "\\" and i + 1 < n:
                    # escape sequence: consume both characters so the escape
                    # cannot hide the closing quote (or, in structure mode,
                    # be misread as anything else)
                    if blank_strings:
                        out[i] = " "
                        out[i + 1] = " "
                    i += 2
                elif ch == quote:
                    i += 1  # the closing quote stays
                    break
                elif ch == "\n":
                    # unterminated literal (should not happen in valid Java)
                    i += 1
                    break
                else:
                    # Both modes consume the interior character by character
                    # (only the structure view blanks it). This is what keeps
                    # comment markers inside string literals ("https://...",
                    # "*.csv/*.xlsx") from firing as real comments.
                    if blank_strings:
                        out[i] = " "
                    i += 1
        else:
            i += 1
    return "".join(out)


def call_arg_spans(view: str, open_paren: int):
    """(start, end) offsets of the top-level arguments of the call whose
    "(" is at open_paren (absolute in the view).

    Both same-length views of a file (structure and literals) share offsets,
    so spans found on the structure view can be read back from the literal
    view with string contents intact. Returns None on unbalanced parens.
    """
    depth, i, n = 0, open_paren, len(view)
    spans, arg_start = [], open_paren + 1
    while i < n:
        ch = view[i]
        if ch in "([{":
            depth += 1
        elif ch in ")]}":
            depth -= 1
            if depth == 0:
                if view[arg_start:i].strip():
                    spans.append((arg_start, i))
                return spans
        elif ch == "," and depth == 1:
            if view[arg_start:i].strip():
                spans.append((arg_start, i))
            arg_start = i + 1
        i += 1
    return None


def enclosing_method(lines_clean: list, line_no: int):
    """Name of the nearest method signature at or above the line (1-based)."""
    for k in range(line_no - 1, -1, -1):
        m = METHOD_SIG_RE.match(lines_clean[k])
        if m:
            return m.group("name")
    return "?"


def line_has_literal_arg(line: str):
    """Does the (structure-view) line carry a string literal of any length?"""
    return bool(STRING_LIT_RE.search(line))


def action_context(lines_raw: list, lines_structure: list, line_no: int,
                   icon_path: str = None):
    """Tooltip/label-style string literal near the use site, if any.

    Looks at the use-site line first (skipping it when it only carries the
    icon path argument), then up to two lines above and below, and takes the
    first string literal found. This is the proximity heuristic the header
    documents; it is a fallback for sites whose label cannot be read from
    the call arguments themselves.
    """
    for delta in (0, -1, 1, -2, 2):
        k = line_no - 1 + delta
        if k < 0 or k >= len(lines_raw):
            continue
        if delta == 0 and line_has_literal_arg(lines_structure[k]):
            continue
        m = STRING_LIT_RE.search(lines_raw[k])
        if m:
            value = m.group(1)
            if icon_path and value.strip() == icon_path:
                # the label equals the icon path: that is the icon argument,
                # not a label; keep looking
                continue
            if IMAGE_PATH_LIT_RE.match(value.strip()):
                # any image resource path literal is an icon argument of
                # some call, not a label; keep looking
                continue
            return value
    return None


def scan_file(relpath: str, text: str):
    """Scan one Java file. Returns (icon_refs, jbutton_sites).

    icon_refs: list of (line, col, icon_path, method, context)
    jbutton_sites: list of (line, col, kind, method, icon_path_or_None,
                          expr_or_None, context) where kind is
                          "constructor" | "setIcon" | "setSelectedIcon" |
                          "setDisabledIcon" | "UIUtils.<name>" and
                          icon_path is set only for statically resolvable
                          literals.
    """
    structure = strip_java_comments(text, blank_strings=True)
    literals = strip_java_comments(text, blank_strings=False)
    lines_raw = text.splitlines()
    lines_structure = structure.splitlines()

    # JButton-typed local declarations: name -> first line (for type
    # attribution of setIcon calls on simple identifiers).
    declarations = {}
    for idx, line in enumerate(lines_structure, start=1):
        for m in DECL_JBUTTON_RE.finditer(line):
            name = m.group("name")
            if name not in declarations:
                declarations[name] = idx

    icon_refs = []
    jbutton_sites = []

    def ctx_at(line_no: int, icon_path: str = None):
        return action_context(lines_raw, lines_structure, line_no, icon_path)

    def literal_arg(call_match, pos: int):
        """Literal value of the pos-th (0-based) argument of a call matched
        in the structure view, or None when not a plain string literal."""
        args = arg_texts(call_match)
        if args is None or pos >= len(args):
            return None
        m = re.fullmatch(r"\"((?:[^\"\\]|\\.)*)\"", args[pos])
        return m.group(1) if m else None

    def line_of(pos: int):
        return structure.count("\n", 0, pos) + 1

    def col_of(pos: int):
        return pos - structure.rfind("\n", 0, pos)

    def method_at(line_no: int):
        return enclosing_method(lines_structure, line_no)

    def arg_texts(call_match):
        """Literal-view text of each top-level argument of the call.

        The call is matched in the structure view; its argument spans are
        read back from the literal view (same offsets), so string contents
        are intact. Returns None on unbalanced parens, [] for no arguments.
        """
        spans = call_arg_spans(structure, call_match.end() - 1)
        if spans is None:
            return None
        return [literals[s:e].strip() for s, e in spans]

    # Surface 1: static RESOURCES.getIconNN("...") refs. In the structure
    # view a string literal is blank to pure whitespace, so "literal
    # argument" is "whitespace-only argument". The path is read back from
    # the literal view.
    for m in ICON_REF_RE.finditer(structure):
        raw = literals[m.start("arg"):m.end("arg")].strip()
        if not (len(raw) >= 2 and raw[0] == '"' and raw[-1] == '"'):
            continue
        line_no = line_of(m.start())
        path = raw[1:-1]
        icon_refs.append((line_no, col_of(m.start()), path,
                          method_at(line_no), ctx_at(line_no, path)))

    # Surface 2: new JButton(...) constructions. The first argument is the
    # button text (label) when it is a string literal.
    for m in NEW_JBUTTON_RE.finditer(structure):
        line_no = line_of(m.start())
        args = arg_texts(m)
        icon_path, expr = None, None
        if args is not None:
            for a in args:
                icon_path, expr = literal_icon(a)
                if icon_path is not None:
                    expr = None
                    break
            if icon_path is None and args:
                # no literal icon found: show the last argument (the usual
                # icon position) so DYNAMIC sites are identifiable
                expr = args[-1] if len(args) > 1 else (args[0] or None)
        label = literal_arg(m, 0)
        if label and IMAGE_PATH_LIT_RE.match(label.strip()):
            label = None  # the "text" is an image path, not a label
        ctx = label if label else ctx_at(line_no, icon_path)
        jbutton_sites.append((line_no, col_of(m.start()), "constructor",
                              method_at(line_no), icon_path, expr, ctx))

    # Surface 2: setIcon / setSelectedIcon / setDisabledIcon on a JButton.
    # Only simple-identifier receivers are attributed, and only when a
    # JButton declaration of that identifier exists in the same file
    # (qualified receivers like outer.field or foo.bar() cannot be typed
    # locally and are skipped, not guessed).
    for m in SET_ICON_RE.finditer(structure):
        recv = m.group("recv")
        if "." in recv or "[" in recv or recv not in declarations:
            continue
        line_no = line_of(m.start())
        args = arg_texts(m)
        icon_path, expr = None, None
        if args is not None:
            icon_path, expr = literal_icon(args[0] if args else "")
        jbutton_sites.append((line_no, col_of(m.start()),
                              "set" + (m.group("variant") or "") + "Icon",
                              method_at(line_no), icon_path, expr,
                              ctx_at(line_no, icon_path)))

    # Surface 2: UIUtils JButton factory calls with an icon parameter.
    for m in UIUTILS_FACTORY_RE.finditer(structure):
        name = m.group("name")
        if name not in UIUTILS_BUTTON_FACTORIES:
            continue
        line_no = line_of(m.start())
        icon_pos, label_pos = UIUTILS_BUTTON_FACTORIES[name]
        args = arg_texts(m)
        icon_path, expr = None, None
        if args is not None and icon_pos < len(args):
            icon_path, expr = literal_icon(args[icon_pos])
        label = literal_arg(m, label_pos) if label_pos is not None else None
        if label and IMAGE_PATH_LIT_RE.match(label.strip()):
            label = None
        ctx = label if label else ctx_at(line_no, icon_path)
        jbutton_sites.append((line_no, col_of(m.start()), "UIUtils." + name,
                              method_at(line_no), icon_path, expr, ctx))

    icon_refs.sort()
    jbutton_sites.sort(key=lambda s: (s[0], s[1], s[2]))
    return icon_refs, jbutton_sites


def literal_icon(arg: str):
    """(icon_path, expression) for an argument.

    icon_path is set only when the argument is exactly a literal
    getIcon<NN>("path") call on any receiver; otherwise the raw expression
    text is returned so the report can show what it could not resolve.
    """
    arg = arg.strip()
    if not arg:
        return None, None
    m = re.fullmatch(r"[A-Za-z_][A-Za-z0-9_.]*\s*\.\s*getIcon\d*\s*\(\s*\"([^\"]*)\"\s*\)", arg)
    if m:
        return m.group(1), None
    return None, arg


def resolve_roots(roots, anchor):
    """Resolve root paths against the anchor directory and keep the ones
    that exist. Sorted by repo-relative path for a stable order."""
    seen, resolved = set(), []
    for r in roots:
        p = os.path.abspath(r) if os.path.isabs(r) else os.path.join(anchor, r)
        if p in seen or not os.path.isdir(p):
            continue
        seen.add(p)
        resolved.append((os.path.relpath(p, REPO_ROOT), p))
    return sorted(resolved)


def collect(roots):
    """Single walk over all roots. Returns (files_scanned, icon_refs, jbutton_sites).

    icon_refs entries:  (relpath, line, col, icon_path, method, context)
    jbutton_sites:      (relpath, line, col, kind, method, icon_path, expr, context)
    """
    icon_refs, jbutton_sites, files_scanned = [], [], 0
    for rel, root in roots:
        for dirpath, dirnames, filenames in os.walk(root):
            dirnames.sort()
            for fn in sorted(filenames):
                if not fn.endswith(".java"):
                    continue
                full = os.path.join(dirpath, fn)
                relpath = os.path.relpath(full, REPO_ROOT)
                with open(full, "r", encoding="utf-8", errors="replace") as f:
                    text = f.read()
                files_scanned += 1
                refs, sites = scan_file(relpath, text)
                icon_refs.extend((relpath,) + r for r in refs)
                jbutton_sites.extend((relpath,) + s for s in sites)
    icon_refs.sort()
    jbutton_sites.sort(key=lambda s: (s[0], s[1], s[2], s[3]))
    return files_scanned, icon_refs, jbutton_sites


def site_context(site):
    """(method, action-context) pair used by the conflict heuristic.

    Accepts both tuple shapes: static refs (rel, line, col, path, method,
    ctx) and JButton sites (rel, line, col, kind, method, path, expr, ctx).
    """
    if len(site) == 6:
        method, ctx = site[4], site[5]
    else:
        method, ctx = site[4], site[7]
    return method, (ctx or "")


def build_report(files_scanned, icon_refs, jbutton_sites, top):
    out = []
    by_path = {}
    for ref in icon_refs:
        by_path.setdefault(ref[3], []).append(ref)
    for site in jbutton_sites:
        if site[5] is not None:
            by_path.setdefault(site[5], []).append(site)

    def key(s):
        # common prefix (relpath, line, col), then the payload start
        return (s[0], s[1], s[2], s[3])

    resolved = sum(1 for s in jbutton_sites if s[5] is not None)
    dynamic = len(jbutton_sites) - resolved

    out.append("JIPipe icon audit report")
    out.append("=========================")
    out.append("")
    out.append(f"files scanned:            {files_scanned}")
    out.append(f"static icon refs:         {len(icon_refs)}")
    out.append(f"unique icon paths:        {len(by_path)}")
    out.append(f"paths used 2+ times:      {sum(1 for p in by_path.values() if len(p) >= 2)}")
    out.append(f"JButton icon sites:       {len(jbutton_sites)} "
               f"({resolved} resolved, {dynamic} DYNAMIC)")
    out.append("")

    # Conflict candidates: icons whose sites carry >= 2 distinct (method,
    # context) pairs. See the header for the heuristic and its limits.
    out.append("Conflict candidates (distinct method/context pairs, top 25)")
    out.append("-------------------------------------------------------------")
    candidates = []
    for path, sites in by_path.items():
        pairs = {site_context(s) for s in sites}
        if len(sites) >= 2 and len(pairs) >= 2:
            candidates.append((path, len(sites), sorted(pairs)))
    candidates.sort(key=lambda c: (-c[1], c[0]))
    if not candidates:
        out.append("(none)")
    for path, count, pairs in candidates[:25]:
        out.append(f"{path}  (sites: {count})")
        for method, ctx in pairs[:6]:
            shown = ctx if ctx else "(no label)"
            out.append(f"    {method}: {shown}")
        if len(pairs) > 6:
            out.append(f"    ... and {len(pairs) - 6} more distinct contexts")
    out.append("")

    # DYNAMIC JButton sites: programmatic icon expressions the scanner
    # could not resolve to a literal path. These are the round-7 gap
    # surfaced explicitly, in stable order.
    out.append("DYNAMIC JButton icon sites (not statically resolvable)")
    out.append("-----------------------------------------------------")
    dynamic_sites = [s for s in jbutton_sites if s[5] is None]
    if not dynamic_sites:
        out.append("(none)")
    for s in dynamic_sites:
        rel, line, col, kind, method, icon_path, expr, ctx = s
        shown = " ".join(expr.split()) if expr else "(no icon argument)"
        out.append(f"    [JButton {kind}] {rel}:{line}  {method}  {shown}")
    out.append("")

    # Per-icon detail (top N most-used paths by default).
    paths_sorted = sorted(by_path, key=lambda p: (-len(by_path[p]), p))
    shown = paths_sorted[:top] if top else paths_sorted
    out.append(f"Icon detail ({len(shown)} paths, most-used first)")
    out.append("----------------------------------------")
    for path in shown:
        sites = sorted(by_path[path], key=key)
        # A use site that carries both a static ref and a JButton entry at
        # the same line is one site; the JButton entry is the more
        # informative one (it shows how the icon is applied).
        by_line = {}
        for s in sites:
            entry = by_line.setdefault((s[0], s[1]), {"jbutton": None, "ref": None})
            if len(s) == 8:
                if entry["jbutton"] is None:
                    entry["jbutton"] = s
            elif entry["ref"] is None:
                entry["ref"] = s
        out.append(f"{path}  ({len(sites)})")
        for (rel, line), entry in sorted(by_line.items(), key=lambda kv: (kv[0][0], kv[0][1])):
            j = entry["jbutton"]
            if j is not None:
                kind, method, icon_path, expr, ctx = j[3], j[4], j[5], j[6], j[7]
                suffix = ""
                if icon_path is None and expr:
                    suffix = "  DYNAMIC: " + " ".join(expr.split())
                elif icon_path is None:
                    suffix = "  (no icon argument)"
                elif ctx:
                    suffix = "  label: " + ctx
                out.append(f"    [JButton {kind}] {rel}:{line}  {method}{suffix}")
            else:
                # Precedence guard (docstring promise): a static ref that shares
                # the line with a JButton entry is the same site, and the JButton
                # entry already printed it, so the static ref is suppressed here.
                r = entry["ref"]
                if r is not None:
                    method, ctx = r[4], r[5]
                    suffix = "  label: " + ctx if ctx else ""
                    out.append(f"    {rel}:{line}  {method}{suffix}")
    out.append("")
    return "\n".join(out)


def main(argv=None):
    parser = argparse.ArgumentParser(
        prog="icon-audit.py",
        description="Report-only icon reference audit for JIPipe Java sources "
                    "(static RESOURCES.getIconNN refs + programmatic-icon "
                    "JButton sites). See the module docstring for the conflict "
                    "heuristic and known limits.",
    )
    parser.add_argument("--roots", nargs="*", default=None,
                        metavar="DIR",
                        help="Java source roots to scan (default: the repo's "
                             "module src/main/java directories, resolved "
                             "against the repository this script lives in). "
                             "Explicit paths are relative to the current "
                             "directory or absolute.")
    parser.add_argument("--output", default=None, metavar="FILE",
                        help="also write the report to FILE (off by default; "
                             "the report is printed to stdout either way)")
    parser.add_argument("--top", type=int, default=150,
                        help="limit the per-icon detail section to the N "
                             "most-used paths (default 150; 0 = all)")
    args = parser.parse_args(argv)

    if args.roots:
        # explicit roots resolve against the current directory
        roots = resolve_roots(args.roots, os.getcwd())
    else:
        # the defaults are repo-relative: resolve against REPO_ROOT so the
        # default run works from any current directory
        roots = resolve_roots(DEFAULT_ROOTS, REPO_ROOT)
    if not roots:
        print("icon-audit: no valid roots found; nothing to scan", file=sys.stderr)
        return 1

    files_scanned, icon_refs, jbutton_sites = collect(roots)
    report = build_report(files_scanned, icon_refs, jbutton_sites,
                          args.top if args.top else None)
    print(report)
    if args.output:
        with open(args.output, "w", encoding="utf-8") as f:
            f.write(report + "\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
