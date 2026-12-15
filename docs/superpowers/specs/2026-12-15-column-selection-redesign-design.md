# Column selection redesign and bulky-parameter audit (#1455)

Milestone: Parameter overhaul v2 (milestone 13). Semver: minor (new
functionality; persisted parameter gains a new mode, old projects keep
loading).

## Intent and why

`TableColumnSourceExpressionParameter` is used by 30+ nodes to pick or
generate a table column. Its editor is a two-row form ("Column source",
"Column name/value") that conflates three different user intents:

- picking an existing column by name,
- picking an existing column via an expression,
- generating a column via a per-row expression.

Users cannot see which of the three they are configuring, and the plain
name case is not actually supported: `ExistingColumn` evaluates the value
as an expression first and silently falls back to treating the raw string
as a column name. The result is the classic confusion of having to know
when quotation marks are needed.

The parameter is redesigned into three explicit modes with a compact
editor, following the round-1 parameter UX overhaul patterns
(`JIPipeDesktopRichSelectionBox`, the standard parameter action button).
A compatibility layer keeps every existing project, example, and script
working unchanged, and a follow-up audit applies the same compactness to
other bulky parameters.

## Goals

- Three explicit modes for the column selector: Column name (plain, the
  default for new parameters), Column name (expression), Generate column
  (expression per row).
- One-row editor: a summary button (icon + label); clicking it opens a
  popup with the mode picker and the editor for the chosen mode.
- Zero-migration compatibility: existing projects, examples, MCP/CLI
  inputs, and nodes keep working unchanged.
- Documentation strings for the parameter updated to describe the modes.
- An audit round over other bulky parameter editors (ranges and similar),
  applying the established patterns where cheap.

## Non-goals

- No redesign of the generic pair parameter system (`JIPipePairParameter`,
  `JIPipeDesktopPairParameterEditorUI`); the column selector gets a
  dedicated editor and the generic path stays as is.
- No change to expression syntax, evaluation engine, or variable sets.
- No migration dialogs or converters; old values load and work as they
  always did.
- The list variant (`TableColumnSourceExpressionParameterList`) keeps the
  standard list editor; it hosts the new single editor per row.

## Anti-goals (failure modes to avoid)

- Old projects failing to load or changing behavior silently.
- A summary button that lies (showing one mode while another is stored).
- Plain mode re-introducing expression evaluation by a side door.
- Breaking the MCP automation contract for existing deployments.

## Constraints

- Persistence format: `TableColumnSourceExpressionParameter` serializes
  as `{"key": "<enum-name>", "value": <expression>}` (custom serializer).
- `AutomationOperationUtils.parseCompositeValue` accepts a bare value and
  keeps the current key; tests pin this (`AutomationUtilityHelpersTest`).
- 26 usage sites construct the parameter with
  `ExistingColumn`/`Generate` and quoted expression strings; those
  constructors and semantics are frozen.
- Editor registration: `ExpressionPlugin.register()` currently registers
  the archetype with a null editor, so the generic pair editor renders it.
- Swing only, theme-aware; the no-em-dash rule applies to all new strings.

## Approaches considered

### A. New mode in the existing enum + dedicated editor (chosen)

Add `ColumnName` to `TableSourceType`. Runtime semantics: take the value
expression's raw string, look it up as a column name, done - no
evaluation, no fallback. The old `ExistingColumn` keeps its exact
evaluate-then-fallback semantics. New enum constants are backward
compatible for loading (Jackson resolves unknown old names fine; old
JIPipe versions cannot load the new name, which is accepted on master).

A dedicated editor replaces the generic pair editor: a summary button
showing the current mode icon and a one-line summary ("Column: Mean" /
"Expression: ..." / "Generate: ..."); the popup holds a three-option
RichSelectionBox-style mode picker and the editor for the active mode
(plain text field vs expression editor). Persistence is unchanged.

- Pro: explicit modes, no data migration, MCP key contract intact, small
  blast radius, matches round-1 patterns.
- Con: two storage spellings for "existing column" (name vs expression);
  mitigated by a documentation note.

### B. Keep two modes, make the UI smart

No new enum value; the editor inspects whether the expression parses and
shows "plain" vs "expression" accordingly.

- Rejected: heuristic display that can disagree with stored state; the
  confusion the issue complains about survives in code and in the API.

### C. Split into three parameter classes

One class per mode, switchable via a union/adaptive parameter.

- Rejected: breaks persistence for every existing project or requires a
  migration layer; 26 usage sites would change; no user-visible gain over
  A.

## The design (as decided with the user)

### Parameter model

- `TableSourceType` gains `ColumnName` (plain). Existing values
  `Generate` and `ExistingColumn` are unchanged.
- `pickOrGenerateColumn` for `ColumnName`: `table.getColumnIndex(raw
  expression string)`; on miss throw the existing
  `JIPipeValidationRuntimeException` ("Could not find column!"), with no
  expression fallback (user decision 2026-12-15).
- `ExistingColumn` keeps its current behavior exactly (evaluate first,
  raw-string fallback), documented as legacy.
- New convenience constructors are additive; existing constructors are
  frozen.

### UI (new dedicated editor)

- `JIPipeDesktopTableColumnSourceParameterEditorUI` (in
  `plugins/parameters/ui/api`), replacing the generic pair editor via
  `registerParameterEditor(TableColumnSourceExpressionParameter.class,
  ...)` in `ExpressionPlugin.register()`; the archetype entry's null
  editor can stay null (the explicit registration wins).
- Collapsed state: one summary button using the standard parameter action
  button style: mode icon + summary text (plain: the name; expression:
  the expression string, truncated; generate: "per row" prefix in the
  tooltip). Borderless composite: no control border around the row.
- Popup (non-modal, `JPopupMenu` anchored to the button):
  - Mode picker rendered as three radio-style options with icons
    (RichSelectionBox-style list, single select; current mode checked).
  - Editor area below: plain mode = text field (live-updates the
    parameter); expression modes = the expression editor panel
    (reusing `JIPipeExpressionDesktopParameterEditorUI`'s embedded editor
    content), live-updating.
  - Switching modes keeps the raw expression string in the value field;
    nothing is lost when switching back and forth.
- No modal dialog anywhere in the flow (user decision 2026-12-15).

### Compatibility

- Old JSON (`{"key":"ExistingColumn"|"Generate", ...}`) loads unchanged
  and behaves unchanged; `ExistingColumn` renders in the expression mode.
- `AutomationUtilityHelpersTest` pinning bare-value parsing is updated:
  a bare value now resolves to the constructor default `ColumnName`; the
  structural contract (bare value keeps the current key) is unchanged.
- `DefineParametersFromTableAlgorithm` and the automation
  `InfoOperations` path keep working via the unchanged pair semantics.

### Documentation

- The `@AddJIPipeDocumentationDescription` of the parameter is rewritten
  to describe the three modes and mark `ExistingColumn` as legacy with
  quotation-mark rules preserved.

## Part 2: bulky-parameter audit (follow-up)

Scope: `JIPipeDesktopNumberRangeParameterEditorUI`,
`JIPipeDesktopIntegerRangeParameterEditorUI`, and other editors flagged
during the pass. Standard: match the compactness of the round-1 editors;
apply the summary-button + popup pattern where an editor occupies
disproportionate vertical space. Changes land as separate commits in the
same MR; anything that would need new persistence is out of scope for
this issue and gets its own.

## Builder-check answers (calls made while resolving the review)

- **Enum labels and icons.** `TableSourceType.toString()` is the fallback
  label for MCP docs (`InfoOperations.putEnumValues`). Labels become
  "Column name", "Column name (expression)", "Generate column (per row)".
  Icons are editor-side only (the enum has no item-info mechanism); no new
  model attribute.
- **Default mode (user ruling 2026-12-15).** `new
  TableColumnSourceExpressionParameter()` defaults to `ColumnName` with an
  empty value (a fresh parameter, e.g. `TableColumnToImageAlgorithm`'s
  `selectedColumn`, is plain-by-default). The bare-value automation
  contract is unchanged: a bare value keeps the constructor default key,
  so the `AutomationUtilityHelpersTest` pins flip to `ColumnName`. Stored
  user data never self-migrates: JIPipe writes all parameters
  exhaustively, so an untouched old project round-trips its stored key
  verbatim; only the key the user picks in the popup creates a newly
  written parameter. Legacy `ExistingColumn` values stay `ExistingColumn`.
- **Expression editor embedding.** The popup hosts a real
  `JIPipeExpressionDesktopParameterEditorUI` through its key/value access
  wrapper (`JIPipeExpressionParameter` sub-access), not a copy-paste.
  If that needs a small reusable seam, add it in the expression UI
  package without changing behavior of existing expression editors.
- **Variables per mode.** Only the expression modes (ColumnNameExpression,
  Generate) show the expression editor and its variables; the plain mode
  shows just the text field. `VariablesInfo` stays class-level.
- **Mode state.** Picking a mode writes the key immediately
  (`setKey`); an untouched legacy `ExistingColumn` stays `ExistingColumn`
  (shown as expression mode) because the editor only writes on user
  interaction; no automatic migration of stored values anywhere.
- **Whitespace and misses.** Plain mode looks up the raw string exactly
  (no trim); an empty name misses like any other unknown name. The miss
  raises the existing `JIPipeValidationRuntimeException` with a plain-mode
  message ("Column '<name>' does not exist in the table") separate from
  the expression wording; the expression/generate path keeps its current
  message.
- **Summary button text.** Expression modes show the raw expression string
  truncated with an ellipsis (no quoting cleanup); no live parse-validity
  state in the button (validation is not in scope).
- **Doc text constraints.** `PlotNodeDocsTest` (jipipe-launcher) requires
  the type doc to contain "Generating columns" or "Selecting columns";
  keep that wording in the rewritten description. The stale "Selecting
  columns by filtering" sentence is removed (that mode does not exist).
- **Enum order.** Nothing persists ordinals; append `ColumnName` at the
  end and rely on name-based persistence.
- **Audit stopping rule (part 2).** Fix the named bulky editors (number
  and integer range editors and any editor that takes a whole row block
  for a single scalar) in the same MR as separate commits; anything that
  would need new persistence or a new control is recorded as an open
  item in the issue, not built here.

## What is left to the builder

- Exact popup layout details (spacing, truncation limits) per the
  measured-text rules in AGENTS.md.
- Verification: headless tests for parameter semantics (mode resolution,
  serialization round trips incl. legacy JSON, bare-value automation
  parsing) plus a temporary Swing harness screenshot for the editor look,
  deleted before the MR per the UI-test policy; the user verifies the
  running app by eye.
