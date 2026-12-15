# Column source redesign (#1455) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Rework `TableColumnSourceExpressionParameter` into three explicit modes (plain column name as default, column name via expression, generate per row) with a compact summary-button + popup editor, and apply the same compactness to the number-range editors.

**Architecture:** Add a `ColumnName` mode to the existing pair-parameter enum; runtime resolution reads the raw expression string as the literal column name with no fallback. A new dedicated editor (`JIPipeDesktopTableColumnSourceParameterEditorUI`) replaces the generic pair editor, hosts a real `JIPipeExpressionDesktopParameterEditorUI` for the expression modes, and writes on every interaction. `ExistingColumn` and `Generate` keep their semantics; stored values never self-migrate.

**Tech Stack:** Java 21, Maven, Swing, Jackson, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-12-15-column-selection-redesign-design.md`

**Branch:** `1455-column-selection-redesign` (cut from `master`; MR carries milestone "Parameter overhaul v2" + `semver::minor`).

## Global Constraints

- No em dashes or en dashes in code, comments, or user-facing strings (AGENTS.md); use plain hyphens.
- Work on a plain branch in this checkout; no worktrees (AGENTS.md).
- Registered IDs (`"table-column-source"`, `"table-column-source:type"`) are stable string literals; do not rename them.
- Persistence format of `TableColumnSourceExpressionParameter` is `{"key": "<ENUM_NAME>", "value": <expression>}`; do not change the serializer.
- `ExistingColumn` keeps evaluate-then-fallback semantics exactly; `Generate` keeps per-row semantics exactly.
- Stored user data never self-migrates: loading and saving an untouched project round-trips the stored key verbatim.
- Text sizes are measured, never hardcoded (AGENTS.md "Never Assume Text Sizes").
- UI tests never gate CI: parameter semantics get permanent JUnit tests; the editor look is verified once with a temporary Swing harness (screenshots), deleted before the MR; the user verifies the running app by eye.
- Swing edits must run on the EDT; do not add threads.
- The MCP doc contract is pinned by `PlotNodeDocsTest` (jipipe-launcher): the type description must contain "Generating columns" or "Selecting columns".
- `jipipe-core` tests load `ij.*` classes through the registered `ImageJLegacyPatcherLauncherSessionListener` (jipipe-core/src/test/resources/META-INF/services/); do not remove it or add `--add-opens` workarounds (AGENTS.md "ImageJ Legacy Patcher Constraint").

## Review Focus

The five inputs most likely to bite a user, each pinned by a test in the named task:

1. **Legacy project round-trip:** an untouched `ExistingColumn` project must load, run, and re-save with the same key and expression (no silent migration). Test: `TableColumnSourceParameterTest.legacyExistingColumnRoundTripsVerbatim` (Task 1).
2. **Bare MCP value:** `parseCompositeValue("Area", ...)` keeps the constructor default key, which is now `ColumnName`. Test: `AutomationUtilityHelpersTest.pairParameterAcceptsABareValueAsColumnName` (Task 1).
3. **Plain mode with a missing column:** must fail with the plain-mode validation error, never fall back to expression evaluation. Test: `TableColumnSourceParameterTest.plainModeFailsForUnknownColumnWithoutFallback` (Task 1).
4. **Expression-mode mode switch keeps the raw string:** toggling between expression modes and plain mode never loses or rewrites the stored expression. Test: `TableColumnSourceParameterTest.modeSwitchKeepsTheRawValue` (Task 1).
5. **MCP docs stay truthful:** `query_node`'s enum values for `table-column-source:type` must list all three modes with the new labels, and the plot type docs must keep the pinned wording. Test: `InfoOperations` enum listing via `ParameterIntrospectionOperationsTest` additions + `PlotNodeDocsTest` must still pass (Tasks 1 and 3).

---

### Task 1: Add the `ColumnName` mode to `TableSourceType`

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/expressions/TableColumnSourceExpressionParameter.java`
- Modify: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/AutomationUtilityHelpersTest.java` (bare-value test only)

**Interfaces:**
- Consumes: existing `TableSourceType` enum, `ResultsTableData.getColumnIndex(String)` (exact `equals` match, returns -1 on miss).
- Produces: `TableSourceType.ColumnName` (new enum constant, appended last); no-arg constructor defaults to `ColumnName` with empty value; `pickOrGenerateColumn` resolves `ColumnName` as literal-name lookup that throws the plain-mode validation error on miss.

- [ ] **Step 1: Write the failing tests**

In `AutomationUtilityHelpersTest`, update `pairParameterAcceptsABareValueAsColumnName` (the existing test at line 72) to pin the new default:

```java
@Test
void pairParameterAcceptsABareValueAsColumnName() {
    Object parsed = AutomationOperationUtils.parseCompositeValue("Area", TableColumnSourceExpressionParameter.class);
    assertInstanceOf(TableColumnSourceExpressionParameter.class, parsed);
    TableColumnSourceExpressionParameter pair = (TableColumnSourceExpressionParameter) parsed;
    assertEquals(TableColumnSourceExpressionParameter.TableSourceType.ColumnName, pair.getKey());
    assertEquals("Area", pair.getValue().getExpression());
}
```

Create `jipipe-core/src/test/java/org/hkijena/jipipe/plugins/expressions/TableColumnSourceParameterTest.java` with the tests that Task 2 will make pass (write all of them now; they fail until Task 2):

```java
package org.hkijena.jipipe.plugins.expressions;

import org.hkijena.jipipe.plugins.tables.datatypes.StringArrayTableColumnData;
import org.hkijena.jipipe.plugins.tables.datatypes.ResultsTableData;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Contract tests for the three column source modes (#1455).
 */
class TableColumnSourceParameterTest {

    @Test
    void defaultConstructorIsPlainColumnNameWithEmptyValue() {
        TableColumnSourceExpressionParameter parameter = new TableColumnSourceExpressionParameter();
        assertEquals(TableColumnSourceExpressionParameter.TableSourceType.ColumnName, parameter.getKey());
        assertEquals("", parameter.getValue().getExpression());
    }

    @Test
    void plainModeResolvesAnExactColumnName() {
        ResultsTableData table = new ResultsTableData();
        table.addColumn("Area", true);
        table.addRow();
        table.setValue(0, 0, "1.0");
        TableColumnSourceExpressionParameter parameter = new TableColumnSourceExpressionParameter(
                TableColumnSourceExpressionParameter.TableSourceType.ColumnName, "Area");
        assertEquals("Area", parameter.pickOrGenerateColumn(table, new JIPipeExpressionVariablesMap()).getLabel());
    }

    @Test
    void plainModeDoesNotEvaluateExpressions() {
        // A string that would fail as an expression must still resolve as a name
        ResultsTableData table = new ResultsTableData();
        table.addColumn("not an expression!", true);
        table.addRow();
        TableColumnSourceExpressionParameter parameter = new TableColumnSourceExpressionParameter(
                TableColumnSourceExpressionParameter.TableSourceType.ColumnName, "not an expression!");
        assertEquals("not an expression!", parameter.pickOrGenerateColumn(table, new JIPipeExpressionVariablesMap()).getLabel());
    }

    @Test
    void plainModeFailsForUnknownColumnWithoutFallback() {
        ResultsTableData table = new ResultsTableData();
        table.addColumn("Area", true);
        table.addRow();
        TableColumnSourceExpressionParameter parameter = new TableColumnSourceExpressionParameter(
                TableColumnSourceExpressionParameter.TableSourceType.ColumnName, "Missing");
        assertThrows(Exception.class, () -> parameter.pickOrGenerateColumn(table, new JIPipeExpressionVariablesMap()));
    }

    @Test
    void modeSwitchKeepsTheRawValue() {
        TableColumnSourceExpressionParameter parameter = new TableColumnSourceExpressionParameter(
                TableColumnSourceExpressionParameter.TableSourceType.ExistingColumn, "\"Area\"");
        parameter.setKey(TableColumnSourceExpressionParameter.TableSourceType.ColumnName);
        assertEquals("\"Area\"", parameter.getValue().getExpression());
        parameter.setKey(TableColumnSourceExpressionParameter.TableSourceType.Generate);
        assertEquals("\"Area\"", parameter.getValue().getExpression());
    }

    @Test
    void legacyExistingColumnRoundTripsVerbatim() throws Exception {
        String json = "{\"key\": \"ExistingColumn\", \"value\": \"Area\"}";
        TableColumnSourceExpressionParameter parameter = org.hkijena.jipipe.utils.json.JsonUtils.readFromString(
                json, TableColumnSourceExpressionParameter.class);
        assertEquals(TableColumnSourceExpressionParameter.TableSourceType.ExistingColumn, parameter.getKey());
        assertEquals("Area", parameter.getValue().getExpression());
        String out = org.hkijena.jipipe.utils.json.JsonUtils.toJsonString(parameter);
        assertTrue(out.contains("\"ExistingColumn\""), "re-saving must write the stored key verbatim: " + out);
    }

    @Test
    void columnNameRoundTrips() throws Exception {
        String json = "{\"key\": \"ColumnName\", \"value\": \"Area\"}";
        TableColumnSourceExpressionParameter parameter = org.hkijena.jipipe.utils.json.JsonUtils.readFromString(
                json, TableColumnSourceExpressionParameter.class);
        assertEquals(TableColumnSourceExpressionParameter.TableSourceType.ColumnName, parameter.getKey());
        String out = org.hkijena.jipipe.utils.json.JsonUtils.toJsonString(parameter);
        assertTrue(out.contains("\"ColumnName\""), "re-saving must write the new key: " + out);
    }
}
```

If `ResultsTableData.addColumn(String, boolean)` or `table.setValue(int, int, Object)` have different signatures, adapt the test setup to build the table with the real API (check `ResultsTableData` and the ImageJ `ResultsTable` backing); the assertions stay as written.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `mvn -q -pl jipipe-core -am test -Dtest=TableColumnSourceParameterTest -DfailIfNoTests=false`
Expected: compilation fails: `ColumnName` cannot be resolved (and the updated `AutomationUtilityHelpersTest` fails to compile for the same reason).

- [ ] **Step 3: Implement the mode in `TableColumnSourceExpressionParameter.java`**

1. Append to the enum (order matters only for generated listings; append at the end):

```java
public enum TableSourceType {
    Generate,
    ExistingColumn,
    ColumnName;

    @Override
    public String toString() {
        switch (this) {
            case Generate:
                return "Generate column (per row)";
            case ExistingColumn:
                return "Select existing column (expression)";
            case ColumnName:
                return "Column name";
            default:
                throw new UnsupportedOperationException();
        }
    }
}
```

2. No-arg constructor defaults to the new mode:

```java
public TableColumnSourceExpressionParameter() {
    super(TableColumnSourceExpressionParameter.TableSourceType.class, JIPipeExpressionParameter.class);
    setKey(TableSourceType.ColumnName);
    setValue(new JIPipeExpressionParameter());
}
```

3. In `pickOrGenerateColumn`, add the `ColumnName` branch before the `ExistingColumn` branch (no expression evaluation, no fallback, exact raw-string lookup, its own error message):

```java
if (getKey() == TableSourceType.ColumnName) {
    int columnIndex = table.getColumnIndex(getValue().getExpression());
    if (columnIndex != -1) {
        return table.getColumnReference(columnIndex);
    }
    throw new JIPipeValidationRuntimeException(new JIPipeValidationReportEntry(JIPipeValidationReportEntryLevel.Error,
            new UnspecifiedValidationReportContext(), "Could not find column!",
            "Column '" + getValue().getExpression() + "' does not exist in the table!",
            "A node requested the column '" + getValue().getExpression() + "', but the table has no column with this name.",
            "Check if the column name is correct."));
}
```

Leave the `ExistingColumn` and `Generate` branches untouched.

4. Rewrite `@AddJIPipeDocumentationDescription` to describe the three modes and mark the legacy mode; it must keep the phrase "Generating columns" (pinned by `PlotNodeDocsTest`):

```java
@AddJIPipeDocumentationDescription(description = "This parameter can be used to either select an existing column from a table or to generate a new column by providing a value for each row." +
        "<ul>" +
        "<li>Column name: Enter the name of an existing column. It is used as-is, without expression evaluation or quotation marks.</li>" +
        "<li>Selecting columns via expression: The value expression must return the name of an existing column. String literals are written in double quotes. Example: <code>\"Mean\"</code></li>" +
        "<li>Generating columns: The value expression is called for each row. Return a string or number. You have access to the other column values inside the row (as variables). Example: <code>Mean + 0.5 * X</code>. " +
        "If you do not provide a valid expression, the expression itself is put in as column value (string)</li>" +
        "</ul>" +
        "Older projects may contain the legacy 'Select existing column' mode, which first evaluates the expression and falls back to treating it as a column name.")
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `mvn -q -pl jipipe-core -am test "-Dtest=TableColumnSourceParameterTest,AutomationUtilityHelpersTest"`
Expected: PASS (both classes).

- [ ] **Step 5: Run the affected downstream test classes**

Run: `mvn -q -pl jipipe-core -am test "-Dtest=SetParameterValueConversionTest,ParameterIntrospectionOperationsTest"`
Expected: PASS. If a test pins the old two-mode enum listing or the old default, update the pin to the new three-mode listing and note it in the commit message.

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/plugins/expressions/TableColumnSourceExpressionParameter.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/AutomationUtilityHelpersTest.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/plugins/expressions/TableColumnSourceParameterTest.java
git commit -m "feat(expressions): column source gains the explicit plain ColumnName mode as default (#1455)"
```

---

### Task 2: Dedicated editor for the column source parameter

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/parameters/ui/api/JIPipeDesktopTableColumnSourceParameterEditorUI.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/expressions/ExpressionPlugin.java` (register the editor)

**Interfaces:**
- Consumes: `TableSourceType.ColumnName` and the default constructor from Task 1; `JIPipeDesktopRichSelectionBox` (button + `JPopupMenu` popup pattern, `UIUtils.createParameterButton`); `JIPipeExpressionDesktopParameterEditorUI` created via `JIPipe.getParameterTypes().createEditorInstance(valueAccess, getDesktopWorkbench(), getParameterTree(), null)` with `valueAccess = new JIPipePairParameterValueAccess<>(getParameterAccess(), getParameter())`; `JIPipePairParameterKeyAccess` for the key editor if needed.
- Produces: editor class registered for `TableColumnSourceExpressionParameter.class`, so every parameter panel renders it instead of `JIPipeDesktopPairParameterEditorUI`.

- [ ] **Step 1: Create the editor class**

Package `org.hkijena.jipipe.plugins.parameters.ui.api`, next to `JIPipeDesktopPairParameterEditorUI`. Structure (write the body per these decisions; this is a Swing view, covered by the temporary harness in Step 3, not by unit tests):

```java
/**
 * Editor for {@link org.hkijena.jipipe.plugins.expressions.TableColumnSourceExpressionParameter}
 * (#1455): a summary button (mode icon + one-line summary) that opens a
 * popup with the three modes and the editor for the active one. Replaces
 * the generic pair editor for this parameter.
 */
public class JIPipeDesktopTableColumnSourceParameterEditorUI extends JIPipeDesktopParameterEditorUI<TableColumnSourceExpressionParameter> {
}
```

Behavior contract (each item is a hard requirement):

1. Collapsed state: one summary button created with `UIUtils.createParameterButton(...)`. Label: for `ColumnName` the raw value string (or a neutral placeholder when empty, e.g. "Column name"); for expression modes the raw expression string truncated with a trailing single ellipsis character; truncation measured via `SwingUtilities.computeStringWidth` against the button's font (never a hardcoded pixel count; the measured-text rule in AGENTS.md). Tooltip: full untruncated text plus the mode label from `TableSourceType.toString()`.
2. Borderless composite: the editor row itself carries no `UIUtils.createControlBorder()` (the collapsed button IS the control).
3. Clicking the button opens a non-modal `JPopupMenu` anchored below the button (`popup.show(button, 0, button.getHeight())`), containing:
   - the three modes as radio-style list items with icons and the `toString()` labels (`JIPipeDesktopRichSelectionBox.Option`-style rows are fine; the current mode is checked);
   - below the mode list, the editor for the active mode: a `JTextField` for `ColumnName` (plain name, no expression chrome), or the embedded expression editor for the other two modes.
4. The embedded expression editor is a real `JIPipeExpressionDesktopParameterEditorUI` built through the standard factory with a `JIPipePairParameterValueAccess` wrapping `getParameterAccess()` and the CURRENT pair instance; rebuild it when the pair instance changes (mode switches replace the pair via `setParameter`). Reuse the popup pattern of `JIPipeDesktopRichSelectionBox.showPopup()` for sizing/anchoring; popup content panel is a `JIPipeDesktopFormPanel`-style vertical box with measured paddings.
5. Every interaction writes immediately (no OK button): picking a mode calls `setKey(...)` then `setParameter(parameter, true)`; edits in the text field or the embedded expression editor write the value live (`setParameter(parameter, false)` for value edits so the popup does not rebuild under the user's cursor; the embedded expression editor already writes through its own access).
6. Mode switch keeps the raw value string untouched (Task 1's `modeSwitchKeepsTheRawValue` pins the model side; the editor must not rewrite the value either).
7. `reload()` re-derives button label, icon, and the active mode from the stored parameter; guard against feedback loops with the existing `preventReload` mechanism of the base class (see `JIPipeDesktopParameterEditorUI.setParameter`).
8. `isUILabelEnabled()` returns `true` (the parameter name column stays).
9. Icons per mode, loaded from `JIPipe.RESOURCES.getIcon16(...)`: use existing action icons (e.g. `actions/text-field.png`, `actions/expression.png` or the closest existing assets; list the exact asset names you picked in the commit message). If no fitting asset exists, use a colored dot rendered in code; do not add binary assets in this task.

- [ ] **Step 2: Register the editor in `ExpressionPlugin.register()`**

After the existing `registerParameterEditor(JIPipeExpressionParameter.class, ...)` line add:

```java
registerParameterEditor(TableColumnSourceExpressionParameter.class, JIPipeDesktopTableColumnSourceParameterEditorUI.class);
```

(The archetype registration keeps its null editor; the explicit registration wins because `createEditorInstance` looks up by exact field class first.)

- [ ] **Step 3: Verify with a temporary Swing harness (screenshots), then delete it**

Per the UI-test policy (AGENTS.md): build a throwaway harness that instantiates the editor against a `JIPipeDummyParameterCollection`-backed `JIPipeManualParameterAccess` (pattern: `createEditorInstanceWithEmbeddedValue` in `JIPipeParameterTypesServiceComponent`), shows one collapsed editor and one open popup for each of the three modes plus a legacy `ExistingColumn` value, and saves screenshots under `/tmp/opencode/1455-editor/`. Run it with the required VM options from AGENTS.md. Verify by eye: collapsed labels for all modes, popup with checked mode, plain text field vs embedded expression editor, legacy value rendering in expression mode. Delete the harness afterwards; commit only the editor.

- [ ] **Step 4: Full core test run**

Run: `mvn -q -pl jipipe-core -am test`
Expected: PASS (no Swing interaction tests; the editor is UI-only).

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/plugins/parameters/ui/api/JIPipeDesktopTableColumnSourceParameterEditorUI.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/plugins/expressions/ExpressionPlugin.java
git commit -m "feat(desktop): dedicated column source editor with mode popup (#1455)"
```

---

### Task 3: Update node docs and pinned doc tests

**Files:**
- Modify: any node class whose tooltip text restates the old two-mode wording (search: `Selecting columns by filtering`, `quotation marks are optional` under `jipipe-core`, `plugins/`).
- Verify (no change expected): `jipipe-launcher/src/test/java/org/hkijena/jipipe/api/automation/operations/PlotNodeDocsTest.java`

**Interfaces:**
- Consumes: the rewritten `@AddJIPipeDocumentationDescription` from Task 1 (the type docs flow into `query_node` output via `InfoOperations.parameterTypeDocs`).
- Produces: MCP-facing docs that describe three modes; `PlotNodeDocsTest` still green.

- [ ] **Step 1: Find stale doc text**

Run: `grep -rn "Selecting columns by filtering\|quotation marks are optional" --include="*.java" jipipe-core plugins`
Expected: the type annotation (already rewritten in Task 1) plus any node-level copies.

- [ ] **Step 2: Update stale copies**

Replace node-level copies of the old wording with a one-line pointer to the three modes ("Column name, column name via expression, or generated per-row expression; see the parameter description"). Keep wording free of em/en dashes.

- [ ] **Step 3: Verify the doc contract tests**

Run: `mvn -q -pl jipipe-launcher -am test -Dtest=PlotNodeDocsTest`
Expected: PASS. If the group-doc assertion (line 74, "double quotes") fails because the rewritten type text no longer feeds that group entry, restore a quoting-rules sentence in the type description rather than editing the test, unless the pin contradicts the three-mode contract; in that case update the test pin and say so in the commit message.

- [ ] **Step 4: Commit**

```bash
git add -A
git commit -m "docs: column source type docs describe the three modes (#1455)"
```

---

### Task 4: Bulky-parameter audit: compact number and integer range editors

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/parameters/ui/library/JIPipeDesktopNumberRangeParameterEditorUI.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/parameters/ui/library/JIPipeDesktopIntegerRangeParameterEditorUI.java`

**Interfaces:**
- Consumes: `UIUtils.createParameterButton`, the summary-button + popup pattern established in Task 2.
- Produces: range editors whose default presentation is one compact row; the slider + min/max fields move into the popup.

- [ ] **Step 1: Audit and list the bulky editors**

Enumerate registered editors that occupy a whole row block for a scalar or pair of scalars. Known: the two range editors. Search for others: `grep -rln "JXMultiThumbSlider\|GridLayout" --include="*ParameterEditorUI.java" jipipe-core plugins`. Record the list in the commit message. Do NOT touch editors that would need new persistence or a new control type; list them as open items in the issue instead.

- [ ] **Step 2: Convert both range editors to the summary-button + popup pattern**

Keep the existing min/max text fields and (for the number range) the multi-thumb slider inside a popup; the collapsed state is one `UIUtils.createParameterButton` labeled with the current `min`-`max` summary (e.g. `0.0 - 1.0`), measured text, live-updated on edits. Reuse the popup anchoring and live-write rules from Task 2 (every interaction writes immediately; `reload()` re-derives the summary; no control border on the collapsed row). No persistence changes; `NumberRangeParameter`/`IntegerRange` serialization is untouched.

- [ ] **Step 3: Verify with the temporary harness (screenshots), then delete it**

Same harness pattern as Task 2 Step 3: collapsed + open states for both editors, one screenshot each; verify by eye; delete the harness.

- [ ] **Step 4: Full core test run**

Run: `mvn -q -pl jipipe-core -am test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/plugins/parameters/ui/library/JIPipeDesktopNumberRangeParameterEditorUI.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/plugins/parameters/ui/library/JIPipeDesktopIntegerRangeParameterEditorUI.java
git commit -m "feat(desktop): compact range editors via summary button + popup (#1455)"
```

---

### Task 5: Verify, document, and prepare the MR

**Files:**
- Create: branch `1455-column-selection-redesign` artifacts only (this task creates no source files).
- Modify: none (docs of record live in the MR description).

**Interfaces:**
- Consumes: all previous tasks.
- Produces: verified branch, pushed, ready for the MR.

- [ ] **Step 1: Full reactor verification in unison**

Run: `mvn clean test` (whole reactor, no `-pl`)
Expected: BUILD SUCCESS; record the test totals from the summary line.

- [ ] **Step 2: Running-application verification handoff**

Tell the user what to check by eye in the running app: the column selector collapsed row in a node with column parameters (e.g. Plot columns, Column to Image), the three modes in the popup, live editing, legacy projects loading unchanged, and the range editors' new collapsed look.

- [ ] **Step 3: Deferred-minors check**

List every deferred minor from Tasks 1-4 here and resolve them before the MR (AGENTS.md "Deferred minors" rule 2). If any remain, they need a stated reason + tracked issue.

- [ ] **Step 4: Push**

```bash
git push -u origin 1455-column-selection-redesign
```

(The MR itself is opened after the user's running-application verification, milestone + `semver::minor` label included.)
