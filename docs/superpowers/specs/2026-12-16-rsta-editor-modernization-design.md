# RSTA code editor modernization (#1124)

Milestone: Parameter overhaul v2 (milestone 13). Semver: minor.

Basis: `docs/investigations/1124-code-editor/investigation.md` (reconstructed
from issue note 6004; the original investigation of 2026-11-15 decided that
RSyntaxTextArea stays and produced the roadmap). The user re-scoped the issue
title to "Improve RSTA code editor" on 2026-12-13, confirming that decision.

## Intent and why

The RSTA-based editors are the surfaces users and agents type into most:
inline expression editors in every parameter panel, the expression builder,
the script editors (ImageJ macro, Python, R, groovy, CLIJ OpenCL kernels),
and the standalone code editor. Today they highlight syntax and nothing
else: the shipped autocomplete jar is unused, invalid expressions are only
flagged in the builder dialog, brackets never auto-close, and the 13+
editor surfaces construct and configure their text areas individually. The
upstream blockers that motivated disabling completion years ago are
understood (parameter assistance + auto-activation, not the choices popup)
and avoidable by policy.

This change makes the editors near-modern within the RSTA ceiling: explicit
completion with signature help, live validation squiggles for expressions,
the one-call RSTA features in the larger editors, a shared editor factory so
surfaces stop diverging, a settings section with a font control, and
dependency/highlighting hygiene.

## Goals

- Completion for expressions (registered functions + variables, signature
  help) available in inline editors and script/code editors; triggered by
  explicit Ctrl+Space.
- Live validation squiggles for expression editors via the RSTA parser
  framework; ErrorStrip in the larger editors.
- One-call features enabled in script/code editors: code folding, mark
  occurrences, whitespace display, ErrorStrip, bookmarks.
- A shared editor factory: one place creates and configures RSTA instances
  (theme, font, features per surface role), replacing per-editor ad-hoc
  construction incrementally.
- A "Code editor" settings section: font family + size, completion on/off,
  auto-close on/off, whitespace display, and feature toggles for the
  one-call features.
- VS Code-style typing feel ported from the Monaco sources: per-language
  auto-close pairs (`languageDefined`), skip-over/overtype, selection
  wrapping, enter actions (the three-line brace block), electric-character
  reindent; the four-rule indent model where the host editor uses it. No
  pair-aware backspace (intentional).
- Hygiene: rsyntaxtextarea 3.6.3 bump, OpenCL (`text/x-opencl-src`)
  highlighting via a C-like token maker mapping.

## Non-goals

- Replacing RSyntaxTextArea (decided; see the investigation).
- Multi-caret editing (explicitly not needed).
- Semantic completion or validation for Python/R (no engine embeddable;
  ceiling documented honestly in the investigation).
- External formatters (black/styler): out of scope this round, recorded as
  future work.
- Auto-activation of completion popups by default (remains opt-in per the
  mitigation policy).

## Anti-goals (failure modes to avoid)

- The historic stuck-autocomplete regressions (upstream AutoComplete #38,
  #91): parameter assistance stays off, no TemplateCompletion, popups must
  dismiss correctly.
- Inline editors regressing in layout or focus behavior (they are small
  fields inside parameter panels).
- Editor surfaces diverging further: new code must go through the factory.
- Regressions in the expression builder dialog (it keeps its own function
  browser; completion there must not fight it).

## Constraints

- fife stack arrives transitively (autocomplete 3.3.2, languagesupport
  3.3.0, rsyntaxtextarea 3.6.0 as of 2026-12-16); a version bump must pin
  explicit dependency management in the root pom and the distribution
  manifests per the packaging rules.
- The ImageJ legacy patcher constraint applies to any test touching editors
  embedded in ImageJ contexts (AGENTS.md).
- Registered settings IDs are stable string literals.
- No em/en dashes; text sizes measured, never assumed; UI verified by the
  user by eye, automated UI verification only as temporary harnesses.
- Every user-triggerable action added to editors (e.g. "Insert variable",
  "Test expression") follows the shortcut/action registry conventions if it
  becomes a registered action; plain popup menu items on the editor's
  context menu do not need registry entries.

## Approaches considered

### Completion: RSTA autocomplete library with custom providers (chosen)

Custom `CompletionProvider`s (expressions: functions from the evaluator
registry plus context variables from the parameter's `VariablesInfo`;
scripts: keyword providers, extendable) fed into the already-shipped
`com.fifesoft:autocomplete` UI, installed on Ctrl+Space only.

- Pro: the library's choices popup, keyboard handling, and display are
  exactly the parts that were never the problem; the fragile parts
  (parameter assistance, auto-activation) stay off; the jar is already
  shipped and unused.
- Con: 3.3.2 is old; bump it together with rsyntaxtextarea.

Rejected: building an own completion popup (re-implements working library
functionality; the investigation attributed the historic freezes to the
library parts we are not enabling).

### Squiggles: RSTA parser framework (chosen)

A `Parser` implementation wrapping `JIPipeExpressionEvaluator.checkSyntax`
per expression editor; RSTA renders squiggles and (in large editors) the
ErrorStrip. For scripts, no Java-side checker exists - no squiggles there
this round.

Rejected: status labels only (today's state; invisible while typing).

### Shared factory: one central factory, incremental migration (chosen)

A factory creates and configures every new RSTA surface (role enum decides
features); existing surfaces migrate to it task by task within this MR.

Rejected: per-editor configuration continued (the divergence this MR exists
to stop); big-bang migration of all surfaces at once (review risk).

### Typing feel: custom input adapter over RSyntaxTextArea (chosen)

The port spec (per-language pair sets as data, auto-close preconditions,
skip-over, selection wrapping, enter actions, electric characters) is
implemented in one shared component installed by the factory; language
pair sets live next to the language definitions. Rejected: upstream
forking or waiting for the open upstream bugs.

## The design (as decided with the user)

- **Wave order**: everything in one MR - expressions (A1 completion + B1
  squiggles) first, then the cheap toggles (C) and hygiene (E), with the
  factory + settings (D) landing where the tasks need them.
- **Completion placement**: inline expression editors AND script/code
  editors; the builder dialog keeps its own function browser (completion
  there optional, off by default to avoid fighting the browser).
- **Mitigation policy** (from the investigation): explicit Ctrl+Space
  trigger; auto-activation opt-in via settings; parameter assistance off;
  no TemplateCompletion; own lightweight signature-help tooltip; completion
  is a setting.
- **Font setting**: code editor font family + size setting applied by the
  factory to every RSTA surface; part of the new settings section.
- **Formatters**: out of scope (future work).
- **Per-language data**: auto-close pair sets and keyword lists are data
  per language (`languageDefined`), registered where the languages are
  defined; expressions use a minimal pair set.
- **OpenCL**: register a `TokenMaker` for `text/x-opencl-src` mapped to the
  C-like syntax, so CLIJ kernels highlight.

## Builder-check answers (calls made while resolving the review)

- **Script editor host (user ruling 2026-12-17).** The factory builds plain
  `RSyntaxTextArea` everywhere, replacing the scijava `EditorPane` in the
  script/code editors. The dormant scijava `LanguageSupport` completion path
  (the machinery blamed for the historic ImageJ-macro freeze) is thereby
  structurally gone. Verify the ImageJ macro (`text/ijm`) token maker
  mapping still resolves without the scijava editor pane; scijava's pref
  machinery is replaced by our settings section.
- **Position-aware syntax check (user ruling 2026-12-17).** The evaluator
  gains an additive position-aware syntax check (token offset + length) for
  the parser adapter; automation validation and the builder dialog keep
  the existing bare `checkSyntax` behavior.
- **Signature help trigger (user ruling 2026-12-17).** Appears
  automatically when typing `(` after a known function name; dismissed on
  Escape, focus loss, or leaving the argument list. Content-anchored, not a
  choices popup.
- **Roadmap D scope (user ruling 2026-12-17).** In: the theme lifecycle fix
  and the "Insert variable" popup action. Out (follow-up): "Test
  expression" - its semantics are undefined.
- **Factory registry (my call).** The factory keeps a registry of live
  editors; theme switches AND settings changes restyle open editors
  immediately (live application), the mechanism behind both the theme
  lifecycle fix and the font/settings live updates.
- **Settings integration (my call).** The code editor settings section
  follows the current composition-based settings model (`AppearanceSectionModel`
  + `registerCompositions`), not a classic standalone sheet; stable
  string-literal setting IDs.
- **Library posture (verified by the builder check).** AutoCompletion's
  defaults already match the mitigation policy (Ctrl+Space trigger,
  auto-activation and parameter assistance off): plain configuration, no
  patching. Version pins: rsyntaxtextarea 3.6.3, autocomplete 3.3.3 (the
  matching 3.x line pair).

## What is left to the builder

- Exact settings section layout and IDs (stable string literals).
- The verbatim typing-feel port spec re-derivation from the VS Code/Monaco
  sources (MIT; note attribution), per the summary in the investigation.
- Which surfaces migrate to the factory inside this MR vs follow-ups
  (minimum: expression editor UI, script editor UI, code editor app).
- Test strategy per the test policy: completion data and provider logic,
  parser adapter behavior (squiggle decisions), pair-set data, and factory
  configuration are unit-testable; editor visuals via temporary harnesses
  only.

## Implementation notes (as built, 2026-12-17)

- **Settings sheet is a plain registered sheet.** The planned
  composition-based integration (composition model +
  `registerCompositions`) did not match the shipped settings tab
  (sections render from registered application sheets); the code editor
  section is a classic `JIPipeDefaultApplicationsSettingsSheet` with the ID
  `org.hkijena.jipipe:code-editor`, category "Appearance & accessibility".
  Documented as a ruling in the ledger.
- **Completion construction.** RSTA's `DefaultCompletionProvider` rejects
  completions whose provider differs from the one they are added to, so the
  providers build their own completions; `JIPipeCompletionData` takes the
  owning provider as an argument. Function completions pass the bare
  function name and override `getDefinitionString()` (the base
  implementation derives the name from the replacement text, which carries
  the inserted parens, and would render `NAME()(params)`).
- **Variables.** The expression identifier is
  `JIPipeExpressionParameterVariableInfo.getKey()`; `getName()` is the
  display name. Variable completions insert the key; the display name goes
  into the tooltip. The completion catalog is re-installable
  (`installExpressionCompletion`): the variable set changes at runtime
  (global parameters, annotations), so the factory stores the variables on
  the editor and re-applies them when the completion setting toggles.
- **Plugin registration is lazy.** `JIPipe.ensureInstance()` creates the
  service, but the plugin registration runs on the first component access
  (`ensureInitialized()`). Tests that read registries (token maker
  mappings, expression functions) must trigger it explicitly.
- **Typing feel.** Pair sets are per-language data (expression, Python, R,
  ImageJ macro, OpenCL; unknown languages get a brackets-only fallback).
  Decision logic is pure and unit-tested: next-character rule,
  quote-not-after-word-char, skip-over, selection wrapping,
  enter-between-pair. Pair-aware backspace intentionally not added.
- **Theme lifecycle.** `ThemeUtils.reapplyCurrentTheme` refreshes the live
  editors via the factory (reflection hook: utils stays decoupled from the
  editor package; a missing editor classpath degrades to no refresh).
- **Screenshot verification.** Verified with a temporary
  `UITestScreenshotDriver` mode on the agent desktop
  (`/data/src/jipipe-documentation` rig, openbox present): expression
  editor with squiggle, completion popup with description window, script
  editor chrome, settings sheet. The temporary mode was removed before
  commit.
