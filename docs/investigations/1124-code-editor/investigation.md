# Investigation: code editor modernization (#1124)

> Reconstructed 2026-12-16 from issue note 6004 (2026-11-15) after the
> original branch `1124-code-editor-investigation` (commit 16da99b4c6) was
> deleted from the remote and all local clones. The distilled findings
> below come from the note; sections marked "re-verified" were checked
> against master on 2026-12-16. The original document's verbatim port spec
> (section J, read from the VS Code/Monaco sources `cursorTypeEditOperations.ts`
> and `autoIndent.ts`) is lost; its content survives only as the summary in
> "Typing feel" and must be re-derived from the VS Code sources when the
> typing-feel work is implemented.
>
> Title history: "New code editor using CEF" -> "New code editor" (2026-10-20)
> -> "Improve RSTA code editor" (2026-12-13, the re-scope after this
> investigation).

## Decision

**RSyntaxTextArea stays.** Replacement options were evaluated and scrapped:

- **CEF + Monaco**: JCEF groundwork already exists in the codebase (CefPlugin,
  jcefmaven 143, per-window client services, jars shipped), but each browser is
  a Chromium renderer (~50-150 MB), which is infeasible for the many inline
  expression editors per parameter panel. Also ~100 MB native bundle per OS.
- **IntelliJ EditorTextField**: not embeddable - every code path requires a
  running IntelliJ Platform application; bootstrapping the platform inside
  JIPipe is unsupported, brittle, and would need PyCharm/R plugin PSI cores
  plus custom platform plugins for IJM/expressions.
- Java solution preferred; multi-caret explicitly not needed.

## Current state

Re-verified 2026-12-16 (values from the 2026-11-15 investigation unless noted):

- 13+ editor surfaces in 4 roles: script editors (dock, window, external),
  inline expression editors, read-only viewers, shared theming. 247 files
  reference `JIPipeExpressionParameter`.
- The fife stack arrives transitively (re-verified via dependency:tree):
  `com.fifesoft:autocomplete:3.3.2`, `com.fifesoft:languagesupport:3.3.0`,
  `com.fifesoft:rsyntaxtextarea:3.6.0`.
- The shipped `com.fifesoft:autocomplete` jar is completely unused; the only
  reference is a commented-out `setAutoCompletionEnabled(true)`
  (`JIPipeDesktopScriptParameterEditorUI`, re-verified).
- OpenCL scripts (CLIJ kernels, `OpenCLKernelScript`) have no highlighting at
  all: no `text/x-opencl-src` token maker is registered anywhere (re-verified).
- fife stack is actively maintained upstream (investigation noted 3.6.3 /
  4.0.1; check current versions when bumping).
- `checkSyntax` exists (`JIPipeExpressionEvaluator.checkSyntax`, re-verified)
  and currently feeds only the expression builder dialog's status checker
  (`ExpressionBuilderSyntaxChecker`) plus automation validation - not the
  editors.

## Why the ImageJ macro editor autocomplete gets stuck (root cause)

Tracked to upstream AutoComplete issues: #38 (open since 2016:
parameter-assistance insert freezes the editor), #91 (hint popups not
dismissed), #93, #94, #97. The fragile parts are parameter assistance +
auto-activation, not the choices popup.

**Mitigation policy** (decided in the investigation):

- explicit Ctrl+Space trigger first; auto-activation is opt-in,
- library parameter assistance off,
- no TemplateCompletion,
- own lightweight signature-help tooltip instead,
- completion remains a setting.

## Typing feel: port spec from the VS Code/Monaco sources

RSyntaxTextArea's input actions are simplistic (verified from source during
the investigation): brackets never auto-close, quotes have narrow rules (with
open upstream bugs #624/#539), no skip-over, Enter does not split `{|}`,
indentation is copy-leading-whitespace, no electric characters.

The original doc contained a normative port spec (section J) read from
`cursorTypeEditOperations.ts` / `autoIndent.ts`. Summary that survives:

- auto-close preconditions: next-character rule, bracket-balance check, no
  quote after a word character, token-context gating,
- skip-over/overtype rules, selection wrapping,
- enter actions (Indent / IndentOutdent / Outdent - the three-line brace
  block), electric-character reindent on typing closers,
- the four-rule indent model (increaseOnPaste? no: increaseIndentPattern,
  decreaseIndentPattern, indentNextLinePattern, unIndentedLinePattern),
- **auto-close strictness: `languageDefined`, defined per language** (pair
  sets are data per language),
- VS Code's missing pair-aware backspace is intentionally not added.

The verbatim spec is lost; re-derive from the VS Code sources when
implementing the typing-feel work (they are MIT licensed; attribute in the
doc comment).

## Modernization roadmap (from the investigation)

Delivered in this change (issue #1124, milestone 13):

- **A: completion** - DELIVERED for expressions (functions from the
  expression function registry, parameter-context variables, signature-help
  parameter lists; explicit Ctrl+Space, auto-activation opt-in) and for
  scripts (per-language keyword lists).
- **B: live validation squiggles** - DELIVERED for expressions via the RSTA
  parser framework on top of the position-aware `checkSyntaxDetailed`
  (offset-anchored ERROR notices; the inline editors show squiggles, no
  dialog).
- **C: one-call features** - DELIVERED per role: folding, mark occurrences,
  whitespace display and ErrorStrip for the script/code-editor roles.
- **D: shared editor factory** - DELIVERED (`JIPipeDesktopCodeEditorFactory`
  with live theme/settings refresh, role model), the "Insert variable" popup
  action, the code editor settings section (`org.hkijena.jipipe:code-editor`)
  and the theme lifecycle fix (`ThemeUtils.reapplyCurrentTheme` refreshes the
  live editors). "Test expression" was not implemented (dropped in the
  design conversation).
- **E: hygiene** - DELIVERED: fife rsyntaxtextarea 3.6.3 + autocomplete
  3.3.3 pins, OpenCL highlighting mapping (C token maker), the scijava
  `EditorPane` replaced with factory-built plain RSTA.

Not delivered (out of scope for this wave, per the design conversation):
external formatters (black/styler), bookmarks UI, pair-aware backspace,
multi-caret.

**Ceiling (documented honestly)**: near-modern for expressions (own language,
own AST - intentions/reformatting tractable); for Python/R a very good
last-generation editor (no semantic engine); multi-caret not reachable and
not needed.

## Open questions (carried into the design conversation, 2026-12-16)

1. First implementation wave: A1+B1 (completion + squiggles for expressions)
   first, or the cheap toggles (C + E) first?
2. Completion in inline editors vs builder dialog only?
3. External formatters (black/styler for Python/R) acceptance?
4. Editor font setting?
5. Target milestone (the issue sits on "Parameter overhaul v2", milestone 13).
