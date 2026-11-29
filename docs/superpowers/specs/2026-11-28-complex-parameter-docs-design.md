# Complex parameter documentation audit - design

Date: 2026-11-28
Status: approved (user directive: "fix the leaky holes now", before the KDB
overhaul in work item 1412)

## Intent and why

Transcript-based agent sessions keep failing on the same class of problem: the
agent can find a parameter but cannot write its VALUE. The contract of complex
parameters (expressions, column pickers, ranges, lists, enums) never reaches the
agent surface, and merging/batch-generation semantics live only in UI tooltips.
This round fixes those holes so the agent is acceptable at its tasks; the
findings feed the centralized-KDB overhaul (work item 1412), which will replace
the patching approach and bind the same content to the desktop documentation
renderers (Help menu, Documentation tab).

## Goals

- `get_node_docs` states the accepted VALUE encoding of every enum, expression,
  list, pair, and range parameter mechanically where possible.
- The batch-generation ("Merging iteration step generation" / "Input
  management") semantics ("All into one batch", "Custom grouping columns", ...)
  are visible to the agent.
- A registry audit gate keeps new complex parameter types from shipping without
  a contract, the same way `TaxonomyFullValidationTest` guards the taxonomy.

## Non-goals

- No new documentation renderer, no KDB restructure (that is work item 1412).
- No changes to set_parameter parsing (it already accepts lenient encodings).
- No per-node hand-written docs beyond what the parameter TYPE provides.

## Approaches considered

1. **Registry audit gate + mechanical surfacing (chosen).** `get_node_docs`
   derives what is derivable (enum value names, UI labels, tooltips from
   `@EnumParameterSettings` item info); hand-written type docs close the
   remaining classes; a launcher-module gate enumerates violations. Rides the
   existing JIPipeParameterTree traversal and the existing KDB/skill surfaces.
2. **LLM rewrite tool** (like `utils/audit-node-descriptions.py`). Rejected for
   this: type contracts live on ~10 parameter CLASSES, not on hundreds of nodes;
   they are short, factual, and better hand-written once.
3. **Report-only audit** (no gate). Rejected: the hole reopens with the next
   complex parameter type.

## The parts decided

- Enum parameters: `get_node_docs` parameter entries gain `values`: an array of
  `{name, label, description}` where name is what set_parameter accepts
  (case-insensitive constant name, per the existing parseEnumValue), label is
  the UI label (toString), description the item info tooltip when the enum
  carries `@EnumParameterSettings(itemInfo = ...)` (render target Unspecified).
  Fallback label: the constant name; missing tooltip: omitted.
- Type docs written for: `JIPipeExpressionParameter` (base), 
  `NumericFunctionExpression`, `PathQueryExpression`, the range parameter
  classes, and the list/pair parameter bases (JSON array / single-item-wrapped /
  pair encodings as `set_parameter` parses them).
- The audit gate (jipipe-launcher, full registry): every parameter of every
  registered node is classified (enum / expression family / list / pair /
  range / other); the gate fails while any enum, expression-family, list,
  pair, or range parameter lacks its contract (enum: mechanically satisfied by
  the values listing; others: non-empty type documentation on the field class).
  The failure message lists every violation so the next class is a one-annotation
  fix. Expression-family membership is decided by "extends
  JIPipeExpressionParameter"; list/pair/range by the known base classes.

## Left to the builder

- The exact violation list from the first audit run (expected: the three
  expression classes above, the range classes, possibly pair/list bases used as
  raw field classes).
- Wording of the type docs (must state the accepted encoding with an example,
  no em dashes).
- Whether the audit needs exclusions for abstract/internal parameter types that
  never appear as leaf parameters (decide from the first run).
