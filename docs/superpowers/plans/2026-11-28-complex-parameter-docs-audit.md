# Complex parameter documentation audit Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every enum, expression, list, pair, and range parameter states its accepted value encoding in `get_node_docs`, enforced by a registry audit gate.

**Architecture:** `get_node_docs` (InfoOperations) derives enum value contracts mechanically from the enum class and its `@EnumParameterSettings` item info; hand-written `@AddJIPipeDocumentationDescription` contracts close the remaining complex classes; a launcher-module audit test walks every parameter of every registered node and fails while a complex parameter lacks its contract.

**Tech Stack:** Java 21, Maven (jipipe-core + jipipe-launcher full-registry tests), Jackson.

**Spec:** `docs/superpowers/specs/2026-11-28-complex-parameter-docs-design.md`

## Global Constraints

- Engine-level tests only; no Swing interaction tests (user verifies UI by eye).
- No em dashes or en dashes in code, Javadoc, or user-facing strings.
- Registered IDs stay stable string literals; docs text is UI-facing copy.
- Launcher tests run with `-am` (`mvn -pl jipipe-launcher -am test`).
- Push + MR only after explicit user confirmation.

## Review Focus

- Enum without `@EnumParameterSettings` (or item info returning null): the entry still lists `values` with names and fallback labels, no crash and no empty `description` fields. Pinned by Task 1's fallback test.
- Expression subclass whose contract sits on the base class: the type-doc resolution walks the superclass chain, so a plain `JIPipeExpressionParameter` field inherits the base contract. Pinned by Task 3's core test.
- Item info that throws for a value (defensive): the values listing skips the description instead of failing the docs call. Pinned by Task 1 implementation + audit run.
- A list-typed parameter stored as a raw `java.util.List` field (not `JIPipeListParameter`): the audit classifies it by assignability, not exact class. Pinned by Task 4's gate classification.
- The audit on the FULL registry must not drown in violations: the gate message lists violations grouped by field class, so the fix is one annotation per class. Verified by Task 4's run.

---

### Task 1: Enum `values` in get_node_docs

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/InfoOperations.java` (GetNodeDocs)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/operations/InfoOperationsTest.java`

**Interfaces:**
- Produces: parameter entries gain `values: [{name, label, description?}]` for enum field classes; `name` = enum constant name (what set_parameter accepts case-insensitively via parseEnumValue), `label` = item info label or toString fallback, `description` = item info tooltip (render target `Unspecified`) when non-blank; omitted when null.

- [ ] **Step 1: Write the failing tests** in InfoOperationsTest: `getNodeDocsListsEnumValues` (a registered core node exposing `jipipe:data-batch-generation/column-matching`, e.g. annotations-to-parameters: the entry has `values` containing `{name: "MergeAll", label: "All into one batch", description: "Merges all data into one batch (if possible)"}` and `{name: "Custom", ...}`), and `getNodeDocsEnumValuesFallBackToNames` (an enum-typed parameter whose class carries no item info: every value has `name`, `label` non-blank, no `description` key when the tooltip is absent).
- [ ] **Step 2: Run to verify RED** - `mvn -pl jipipe-core test -Dtest=InfoOperationsTest -Dsurefire.failIfNoSpecifiedTests=false`
- [ ] **Step 3: Implement** `putEnumValues(access, entry)` in InfoOperations: when `access.getFieldClass().isEnum()`, read `@EnumParameterSettings.itemInfo()`, instantiate, resolve label/tooltip per constant (render target `Unspecified`, defensive try/catch), write the `values` array. Update the operation description to state that enums list their accepted values.
- [ ] **Step 4: Run to verify GREEN** (same command)
- [ ] **Step 5: Commit** - `feat(#1412-prep): get_node_docs lists enum values with their UI labels and tooltips`

### Task 2: Type-doc superclass walk

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/InfoOperations.java` (parameterTypeDocs)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/operations/InfoOperationsTest.java`

**Interfaces:**
- Produces: `parameterTypeDocs(access)` resolves the field class's `@AddJIPipeDocumentationDescription`; when the exact class has none, it walks the superclass chain (excluding Object) and uses the nearest ancestor's contract. Reused by the audit gate as `DocumentationUtils`-style static helper `InfoOperations.findParameterTypeDocs(Class<?>)` returning String or null.

- [ ] **Step 1: Write the failing test** `getNodeDocsInheritsTypeDocsFromSuperclass`: a core-registered parameter whose field class extends a documented base (e.g. a `StringQueryExpression`-typed parameter once the base carries docs in Task 3; pick the concrete parameter during implementation from the registry) carries the base contract text.
- [ ] **Step 2: RED** (same command as Task 1)
- [ ] **Step 3: Implement** the superclass walk in `parameterTypeDocs` + expose `findParameterTypeDocs(Class<?>)`.
- [ ] **Step 4: GREEN**
- [ ] **Step 5: Commit** - `feat(#1412-prep): parameter type docs resolve through the superclass chain`

### Task 3: Write the missing complex-type contracts

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/expressions/JIPipeExpressionParameter.java`, `NumericFunctionExpression.java`, `PathQueryExpression.java`
- Modify: the range parameter classes the audit flags (expected under `plugins/parameters/library/primitives/`), and list/pair bases if the audit flags raw fields
- Test: enforced by Task 4's gate (this task makes it pass)

**Interfaces:**
- Consumes: `findParameterTypeDocs` from Task 2 (the gate uses it).
- Produces: every gated complex parameter class carries a contract stating the accepted encoding with one concrete example (expression language pointer for the base expression; per-row numeric evaluation for NumericFunctionExpression; the `".png" IN name` path-query form matching the existing folder-list docs; the `1-3,5,7-9` range syntax; the JSON-array / single-item-wrapped list encoding and the pair encoding that set_parameter parses).

- [ ] **Step 1: Add the contracts** (verify each class's actual encoding against its parsing code before writing: PathQueryExpression examples, range syntax from the range class's parser, pair parsing in JIPipeAutomationAPI.setParameter).
- [ ] **Step 2: Verify with the audit run** (Task 4 Step 2 reports zero violations for these families).

### Task 4: The registry audit gate

**Files:**
- Test (create): `jipipe-launcher/src/test/java/org/hkijena/jipipe/api/parameters/ComplexParameterDocsAuditTest.java`

**Interfaces:**
- Consumes: `InfoOperations.findParameterTypeDocs(Class<?>)` (Task 2), `JIPipeParameterTree` traversal, full registry in jipipe-launcher.
- Produces: `ComplexParameterDocsAuditTest.theRegistryHasNoUndocumentedComplexParameters` - walks every registered node, classifies each leaf parameter's field class (enum: satisfied mechanically; expression family: `JIPipeExpressionParameter.class.isAssignableFrom`; list: `JIPipeListParameter` or `java.util.List` assignable; pair: `JIPipePairParameter` assignable; range: the range base classes found in Task 3 Step 1), and fails while a gated parameter has no resolvable type docs. Failure message groups violations by field class with one example node id each.

- [ ] **Step 1: Write the gate** and run it to get the first violation report (RED lists the real holes - feed Task 3's class list from it).
- [ ] **Step 2: Iterate Tasks 3/4 until GREEN** - `mvn -pl jipipe-launcher -am test -Dtest=ComplexParameterDocsAuditTest -Dsurefire.failIfNoSpecifiedTests=false`
- [ ] **Step 3: Pin the concrete transcript-7 case**: assert the merge node's `jipipe:data-batch-generation/annotation-matching-method` entry lists `CustomExpression` among its values (launcher test, can live in the audit test class as a second @Test).
- [ ] **Step 4: Commit** - `test(#1412-prep): the registry audit gate for complex parameter contracts`

### Task 5: Knowledge-layer sentence + full verification

**Files:**
- Modify: `jipipe-core/src/main/resources/org/hkijena/jipipe/ai/kdb/entries/core-semantics/concepts/annotations-and-batch-processing.yaml` (one sentence naming the column-matching values: MergeAll = "All into one batch", SplitAll, Custom grouping columns)
- Verify: core + launcher suites, dash check

- [ ] **Step 1: Add the KDB sentence**
- [ ] **Step 2: Run** `mvn -pl jipipe-core -am test` and `mvn -pl jipipe-launcher -am test` - expect green
- [ ] **Step 3: Dash check on all touched files**
- [ ] **Step 4: Commit** - `docs(#1412-prep): the KDB batch-processing entry names the column matching strategies`
