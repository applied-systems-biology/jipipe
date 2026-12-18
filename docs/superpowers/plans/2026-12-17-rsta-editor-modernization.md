# RSTA Code Editor Modernization (#1124) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the RSTA editors near-modern within the RSTA ceiling: explicit completion with signature help, live validation squiggles for expressions, the one-call RSTA features, a shared editor factory with live theming and a settings section, VS Code-style typing feel, and dependency/OpenCL hygiene.

**Architecture:** A new `org.hkijena.jipipe.desktop.commons.components.editor` package owns everything: `JIPipeDesktopCodeEditorFactory` creates and configures RSTA surfaces per role, keeps a live-editor registry for theme/settings refresh, and installs the typing-feel adapter; completion providers and the squiggle parser adapter are role-based components fed from existing data (function registry, parameter variables, evaluator syntax check). The script/code editors move from scijava's `EditorPane` to factory-built plain `RSyntaxTextArea`. The evaluator gains an additive position-aware syntax check.

**Tech Stack:** Java 21, Maven, Swing, RSyntaxTextArea 3.6.3, AutoComplete 3.3.3, JUnit 5. Branch `1124-rsta-editor-modernization` (already exists with the reconstructed investigation doc).

**Spec:** `docs/superpowers/specs/2026-12-16-rsta-editor-modernization-design.md`
**Investigation:** `docs/investigations/1124-code-editor/investigation.md`

## Global Constraints

- No em dashes or en dashes in code, comments, or user-facing strings (AGENTS.md); use plain hyphens.
- Work on a plain branch in this checkout (already created); no worktrees.
- Mitigation policy (binding): explicit Ctrl+Space trigger, auto-activation opt-in via settings, parameter assistance OFF, no TemplateCompletion; own lightweight signature-help tooltip; completion is a setting.
- AutoCompletion defaults already match the policy (verified): plain configuration, no patching.
- Version pins: `rsyntaxtextarea` 3.6.3, `autocomplete` 3.3.3 (matching 3.x pair); pin via explicit dependency management in the root pom; check the distribution manifests if versions are listed there.
- Registered IDs (settings keys, action ids) are stable string literals.
- Text sizes measured, never hardcoded; UI visuals verified with temporary harnesses only (deleted before commit); the user verifies the running app by eye.
- Test policy: unit-test the logic (completion data/providers, position-aware syntax check, squiggle notice decisions, pair-set data, factory configuration, settings keys); no Swing interaction tests.
- `jipipe-core` tests rely on `ImageJLegacyPatcherLauncherSessionListener`; do not remove it or add `--add-opens` workarounds.
- The scijava `EditorPane` is replaced by factory-built plain `RSyntaxTextArea` in the script/code editors; the ImageJ macro `text/ijm` token maker mapping must still resolve.
- Settings: composition-based model (`AppearanceSectionModel` + `registerCompositions`), live application to open editors via the factory registry; a new section "Code editor" (own merged section, stable id).
- Signature help: appears when typing `(` after a known function name; dismissed on Escape, focus loss, or leaving the argument list. Content-anchored tooltip, not a choices popup.
- Popup actions: "Insert variable" in; "Test expression" out (follow-up).
- Type `Parser` adapter: squiggles for expression editors only; scripts get no squiggles.
- New user-triggerable actions that become registered actions use stable string-literal IDs; plain popup menu items on the editor context menu need no registry entry.
- Long-running commands run in the background with completion notification (AGENTS.md 2026-12-16).

## Review Focus

The five inputs/failure modes most likely to bite a user, each pinned by a test in the named task:

1. **Unbalanced/invalid expressions keep editing fluid:** typing `(` in an inline expression editor must not block, freeze, or steal focus; the squiggle appears only after the parser reports the error. Test: `PositionAwareSyntaxCheckTest.unmatchedParenReportsPosition` + `ExpressionParserTest.invalidExpressionProducesNoticeAtTokenOffset` (Task 1, Task 4).
2. **Typing `"` in plain text vs expression:** auto-close must not fire after a word character (precondition), and pair sets are per-language data. Test: `AutoClosePairSetTest.quoteNotClosedAfterWordChar` + per-language data test (Task 6).
3. **Completion popup dismisses on Escape and never auto-fires by default:** explicit Ctrl+Space only. Test: `CompletionProviderTest` data + `CompletionSettingsDefaultTest.autoActivationOffByDefault` (Task 5, Task 3).
4. **Legacy script editors load and run unchanged:** the scijava `EditorPane` replacement must keep syntax style settings (`code.getMimeType()`), tab size, and the ImageJ macro token maker resolvable. Test: `ScriptEditorMigrationTest.mimeTypeMappingResolvesForAllLanguages` + existing script parameter tests (Task 8).
5. **Ijm token maker mapping still resolves without the scijava editor pane:** the `text/ijm` token maker comes from the scijava jar and is registered via the factory; missing registration shows uncolored macro scripts. Test: `ScriptEditorMigrationTest.ijmTokenMakerResolves` (Task 8). Also: the squiggles parser must not loop (RSTA parser runs on the EDT via document listener) - test `ExpressionParserTest.parserDoesNotLoopOnItsOwnNoticeChanges` (Task 4) uses a parser call counter.

---

### Task 1: Position-aware syntax check in the evaluator

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/expressions/JIPipeExpressionEvaluator.java` (around `checkSyntax`, line 435)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/plugins/expressions/PositionAwareSyntaxCheckTest.java`

**Interfaces:**
- Consumes: existing `tokenize(String, boolean, boolean)` (public, deterministic) and `checkSyntax` loop.
- Produces: `public SyntaxCheckResult checkSyntaxDetailed(String expression)` returning null-or-result; `public static final class SyntaxCheckResult { String message; int startOffset; int length; }`; the existing `checkSyntax` delegates and keeps its exact behavior/messages.

- [ ] **Step 1: Write the failing test**

```java
package org.hkijena.jipipe.plugins.expressions;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PositionAwareSyntaxCheckTest {

    @Test
    void validExpressionHasNoResult() {
        assertNull(JIPipeExpressionParameter.getEvaluatorInstance().checkSyntaxDetailed("1 + 2"));
    }

    @Test
    void unmatchedParenReportsPosition() {
        JIPipeExpressionEvaluator.SyntaxCheckResult result =
                JIPipeExpressionParameter.getEvaluatorInstance().checkSyntaxDetailed("1 + (2");
        assertNotNull(result);
        assertTrue(result.getMessage().contains("parenthes"), result.getMessage());
        assertTrue(result.getStartOffset() >= 0);
        assertTrue(result.getLength() > 0);
        assertEquals("1 + (2".length(), result.getStartOffset() + result.getLength(), "the unclosed opener is the squiggle anchor");
    }

    @Test
    void unmatchedClosingParenReportsItsToken() {
        JIPipeExpressionEvaluator.SyntaxCheckResult result =
                JIPipeExpressionParameter.getEvaluatorInstance().checkSyntaxDetailed("1 + 2)");
        assertNotNull(result);
        assertEquals(5, result.getStartOffset());
        assertEquals(1, result.getLength());
    }

    @Test
    void plainCheckSyntaxBehaviorIsUnchanged() {
        assertNull(JIPipeExpressionParameter.getEvaluatorInstance().checkSyntax("1 + 2"));
        assertNotNull(JIPipeExpressionParameter.getEvaluatorInstance().checkSyntax("1 + (2"));
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -q -pl jipipe-core test -Dtest=PositionAwareSyntaxCheckTest`
Expected: compilation failure: `checkSyntaxDetailed` / `SyntaxCheckResult` do not exist.

- [ ] **Step 3: Implement the position-aware check**

Add `SyntaxCheckResult` with `message` (same texts as today: "Unmatched parentheses!", "Unmatched brackets!", "Literal follows another literal!", and the other existing branches), `startOffset`, `length` (token length). The tokenizer's public `tokenize` returns tokens; recover offsets by walking the expression string alongside the token list (skip whitespace between tokens is not enough - strings and operators make that wrong). Prefer: add a package-private `tokenizeWithPositions(String, boolean, boolean)` returning `List<TokenSpan>` (text, start, end) built from the same scan, and make `tokenize` delegate to it (pure refactor, keep `tokenize` output identical - the existing test suite pins it). `checkSyntaxDetailed` runs the same state machine over the spans, returning the span of the offending token (for unclosed openers: the opener's span; for a trailing literal: the literal's span). `checkSyntax` becomes `result == null ? null : new IllegalArgumentException(result.getMessage())`.

- [ ] **Step 4: Run tests**

Run: `mvn -q -pl jipipe-core test -Dtest=PositionAwareSyntaxCheckTest,AutomationUtilityHelpersTest`
Expected: PASS. Then `mvn -q -pl jipipe-core test -Dtest=*Expression*Test` should stay green (tokenize refactor).

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/plugins/expressions/JIPipeExpressionEvaluator.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/plugins/expressions/PositionAwareSyntaxCheckTest.java
git commit -m "feat(expressions): position-aware syntax check for editor squiggles (#1124)"
```

---

### Task 2: Dependency pins (rsyntaxtextarea 3.6.3, autocomplete 3.3.3)

**Files:**
- Modify: root `pom.xml` (dependencyManagement), check `dist/` manifests for version mentions.

**Interfaces:**
- Consumes: current transitive stack (autocomplete 3.3.2, languagesupport 3.3.0, rsyntaxtextarea 3.6.0).
- Produces: pinned versions in the reactor.

- [ ] **Step 1: Find the pins**

Run: `grep -rn "fifesoft\|rsyntaxtextarea\|autocomplete" pom.xml jipipe-core/pom.xml dist/ 2>/dev/null | grep -v target`
Expected: transitive only (nothing pinned in pom; check dist-info.json).

- [ ] **Step 2: Pin in the root pom's dependencyManagement**

Add explicit `com.fifesoft:rsyntaxtextarea:3.6.3` and `com.fifesoft:autocomplete:3.3.3` (and `languagesupport` at the version Maven resolves, check with `mvn -pl jipipe-core dependency:tree -Dincludes=com.fifesoft` after the bump). If `dist/dist-info.json` lists jar versions, bump there too.

- [ ] **Step 3: Verify resolution and tests**

Run: `mvn -pl jipipe-core dependency:tree -Dincludes=com.fifesoft` — expected: 3.6.3 / 3.3.3 shown. Then `mvn -q -pl jipipe-core test -Dtest=PositionAwareSyntaxCheckTest`.
Expected: PASS (compiles against 3.6.3).

- [ ] **Step 4: Commit**

```bash
git add pom.xml
git commit -m "chore: pin rsyntaxtextarea 3.6.3 and autocomplete 3.3.3 (#1124)"
```

---

### Task 3: Code editor settings section

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/settings/application/JIPipeDesktopCodeEditorApplicationSettings.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/JIPipeDesktopCodeEditorSection.java` (merged-section composition, following `JIPipeDesktopAppearanceSection`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/settings/StandardSettingsPlugin.java` (register sheet + composition)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/AppearanceSectionModel.java` or the settings tab section list (wherever merged sections are enumerated)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/plugins/settings/CodeEditorSettingsTest.java`

**Interfaces:**
- Consumes: `JIPipeDefaultApplicationsSettingsSheet`, the composition pattern (`AppearanceSectionModel.Section`, `registerMergedPage`, `registerAbsorbedSheet`).
- Produces: `JIPipeDesktopCodeEditorApplicationSettings` with sheet id `"org.hkijena.jipipe:code-editor"`, block key scheme `sheet:org.hkijena.jipipe:code-editor`, fields: `fontFamily` (String, default derived from the current style), `fontSize` (int, default current tiny/normal font size), `completionEnabled` (boolean, default true), `completionAutoActivation` (boolean, default false), `autoCloseEnabled` (boolean, default true), `whitespaceVisible` (boolean, default false), `codeFolding` (boolean, default true), `markOccurrences` (boolean, default true), `errorStrip` (boolean, default true); section id `"code-editor"`, title "Code editor".

- [ ] **Step 1: Write the failing test**

```java
package org.hkijena.jipipe.plugins.settings;

import org.hkijena.jipipe.JIPipe;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CodeEditorSettingsTest {

    @Test
    void settingsSheetRegistersWithStableIdAndDefaults() {
        JIPipe.ensureInstance();
        var sheet = JIPipe.getSettings().getById("org.hkijena.jipipe:code-editor",
                org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopCodeEditorApplicationSettings.class);
        assertNotNull(sheet);
        assertTrue(sheet.isCompletionEnabled(), "completion on by default");
        assertFalse(sheet.isCompletionAutoActivation(), "auto-activation opt-in (mitigation policy)");
        assertTrue(sheet.isAutoCloseEnabled());
        assertTrue(sheet.isCodeFolding());
        assertTrue(sheet.isMarkOccurrences());
        assertTrue(sheet.isErrorStrip());
        assertFalse(sheet.isWhitespaceVisible());
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -q -pl jipipe-core test -Dtest=CodeEditorSettingsTest`
Expected: compilation failure: class does not exist.

- [ ] **Step 3: Implement the sheet + section registration**

Follow the pattern of `JIPipeDesktopAppearanceApplicationSettings` + `JIPipeDesktopAppearanceSection.registerCompositions()`: the sheet class with `@SetJIPipeDocumentation` on parameters and the stable `ID` constant; the section class registering the merged page and absorbing the sheet; register both in `StandardSettingsPlugin.register(...)` next to the appearance block. Enumerate the new section where merged sections are listed (search `SECTION_KEYBOARD` usages).

- [ ] **Step 4: Run tests**

Run: `mvn -q -pl jipipe-core test -Dtest=CodeEditorSettingsTest,SettingsPaletteKeysTest`
Expected: PASS; update the palette-keys pin if it enumerates sections (check the test).

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/plugins/settings/application/JIPipeDesktopCodeEditorApplicationSettings.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/JIPipeDesktopCodeEditorSection.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/plugins/settings/StandardSettingsPlugin.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/plugins/settings/CodeEditorSettingsTest.java
git commit -m "feat(settings): code editor settings section with font, completion and feature toggles (#1124)"
```

---

### Task 4: Expression squiggles parser adapter

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/editor/JIPipeExpressionParser.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/editor/ExpressionParserTest.java`

**Interfaces:**
- Consumes: `JIPipeExpressionEvaluator.checkSyntaxDetailed` (Task 1).
- Produces: `public final class JIPipeExpressionParser implements org.fife.ui.rsyntaxtextarea.parser.Parser` with `getParserNoticeList(RSyntaxDocument)` mapping the syntax check result to one `DefaultParserNotice(Severity.ERROR, message, line, offset, length)`; no notice for valid expressions; re-entry guard so the parser never loops on its own notice-producing document changes.

- [ ] **Step 1: Write the failing test**

```java
package org.hkijena.jipipe.desktop.components.editor; // actual package: org.hkijena.jipipe.desktop.commons.components.editor

import org.fife.ui.rsyntaxtextarea.RSyntaxDocument;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ExpressionParserTest {

    @Test
    void invalidExpressionProducesNoticeAtTokenOffset() {
        JIPipeExpressionParser parser = new JIPipeExpressionParser();
        RSyntaxDocument doc = new RSyntaxDocument("text/expression");
        try { doc.insertString(0, "1 + 2)", null); } catch (Exception e) { fail(e); }
        var notices = parser.parse(doc, "1 + 2)");
        assertEquals(1, notices.size());
        assertEquals(5, notices.get(0).getOffset());
        assertEquals(1, notices.get(0).getLength());
    }

    @Test
    void validExpressionProducesNoNotice() {
        JIPipeExpressionParser parser = new JIPipeExpressionParser();
        RSyntaxDocument doc = new RSyntaxDocument("text/expression");
        try { doc.insertString(0, "1 + 2", null); } catch (Exception e) { fail(e); }
        assertTrue(parser.parse(doc, "1 + 2").isEmpty());
    }
}
```

(Use the real `Parser` API: `ParseResult parse(RSyntaxDocument doc, String style)`; adapt the call to the 3.6.3 signature.)

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -q -pl jipipe-core test -Dtest=ExpressionParserTest`
Expected: compilation failure (class missing).

- [ ] **Step 3: Implement the parser adapter**

`parse` runs `JIPipeExpressionParameter.getEvaluatorInstance().checkSyntaxDetailed(style)`; on a result build `ParseResult` with one `DefaultParserNotice` (Severity.ERROR, message, line from document, token offset, token length). Guard against re-entrancy with a boolean flag (return empty result while inside). Empty/whitespace text is valid.

- [ ] **Step 4: Run tests**

Run: `mvn -q -pl jipipe-core test -Dtest=ExpressionParserTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/editor/JIPipeExpressionParser.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/editor/ExpressionParserTest.java
git commit -m "feat(editor): expression squiggles parser adapter (#1124)"
```

---

### Task 5: Completion data + providers

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/editor/JIPipeExpressionCompletionProvider.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/editor/JIPipeKeywordCompletionProvider.java` (script languages; per-language keyword lists as data)
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/editor/JIPipeCompletionData.java` (data-only: builds function completions from `JIPipe.getInstance().getExpressionFunctions().getRegisteredExpressionFunctions()` and variable completions from a `Set<JIPipeExpressionParameterVariableInfo>`)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/editor/CompletionProviderTest.java`

**Interfaces:**
- Consumes: `JIPipe.getInstance().getExpressionFunctions().getRegisteredExpressionFunctions()` (`ExpressionFunctionEntry.getName()/getDescription()/getFunction().getSignature()`), `JIPipeExpressionParameterVariableInfo`.
- Produces: `JIPipeCompletionData.functionCompletions()` -> `List<Completion>` (label = `NAME(<signature args>)`, `Completion.CompletionType.FUNCTION`, `children` = parameter names from `ExpressionFunction.getParameterInfo(i).getName()` where `getMaximumArgumentCount()`; varargs `...` when `Integer.MAX_VALUE`); `JIPipeCompletionData.variableCompletions(Set<JIPipeExpressionParameterVariableInfo>)` -> `Completion.VARIABLE`; `JIPipeExpressionCompletionProvider.AutoCompleteProvider` implementing `getCompletions`/`getParameterList` (signature strings for the signature-help tooltip) with default `getAutoActivationCharacters()` = null (no auto-activation; Ctrl+Space always works).

- [ ] **Step 1: Write the failing tests**

```java
package org.hkijena.jipipe.desktop.commons.components.editor;

import org.fife.ui.autocomplete.Completion;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CompletionProviderTest {

    @Test
    void functionCompletionsCarrySignatureAndChildren() {
        var completions = JIPipeCompletionData.functionCompletions();
        assertFalse(completions.isEmpty());
        Completion c = completions.stream().filter(x -> x.getInputText().startsWith("ABS(")).findFirst().orElse(null);
        assertNotNull(c, "ABS function completion must exist: " + completions.size());
        assertEquals(Completion.CompletionType.FUNCTION, c.getType());
        assertTrue(c.getReplacementText().startsWith("ABS("));
    }

    @Test
    void variableCompletionsUseDisplayNameAndDescription() {
        var info = new org.hkijena.jipipe.plugins.expressions.JIPipeExpressionParameterVariableInfo("value", "value", "current column");
        var completions = JIPipeCompletionData.variableCompletions(java.util.Set.of(info));
        assertEquals(1, completions.size());
        assertEquals(Completion.CompletionType.VARIABLE, completions.get(0).getType());
    }

    @Test
    void expressionProviderOffersNoAutoActivation() {
        var provider = new JIPipeExpressionCompletionProvider(java.util.List.of()).getAutoCompleteProvider();
        assertNull(provider.getAutoActivationCharacters(), "mitigation policy: explicit Ctrl+Space only by default");
    }

    @Test
    void keywordProviderCarriesLanguageKeywords() {
        var provider = new JIPipeKeywordCompletionProvider("python", java.util.List.of("def", "for", "if")).getAutoCompleteProvider();
        var completions = provider.getCompletions(null, "text/python", null, 0, new char[0]);
        assertTrue(completions.stream().anyMatch(c -> c.getInputText().equals("def")));
    }
}
```

(If the function registry needs the JIPipe runtime in tests, call `JIPipe.ensureInstance()` first; adapt the `AutoCompleteProvider.getCompletions` call signature to the real autocomplete 3.3.3 API.)

- [ ] **Step 2: Run the tests to verify they fail**

Run: `mvn -q -pl jipipe-core test -Dtest=CompletionProviderTest`
Expected: compilation failure.

- [ ] **Step 3: Implement the data + providers**

`JIPipeExpressionCompletionProvider` takes the parameter variables (source of truth = the parameter's `VariablesInfo`, as the editor UI already loads them) and wraps `AutoCompleteProvider` with `JIPipeCompletionData.functionCompletions()` plus `variableCompletions(...)`. `getParameterList` returns the signature text per function for the signature-help tooltip. `JIPipeKeywordCompletionProvider` maps a mime type to its keyword list (data supplied by the factory, Task 7).

- [ ] **Step 4: Run tests**

Run: `mvn -q -pl jipipe-core test -Dtest=CompletionProviderTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/editor/JIPipeCompletionData.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/editor/JIPipeExpressionCompletionProvider.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/editor/JIPipeKeywordCompletionProvider.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/editor/CompletionProviderTest.java
git commit -m "feat(editor): completion data and providers for expressions and script keywords (#1124)"
```

---

### Task 6: Typing-feel adapter (auto-close, skip-over, enter actions, indent)

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/editor/JIPipeAutoClosePairSet.java` (per-language pair data)
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/editor/JIPipeTypingFeelAdapter.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/editor/AutoClosePairSetTest.java` (pure data + precondition logic, no Swing)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/editor/TypingFeelPreconditionTest.java`

**Interfaces:**
- Consumes: nothing from earlier tasks (pure logic), the factory installs it (Task 7).
- Produces: `JIPipeAutoClosePairSet.forMimeType(String mimeType)` returning per-language pair data (pairs: (), [], {}, `"` `"`, `'` `'` for expression; language-specific sets for python, ijm, R, groovy, OpenCL); `public static boolean shouldAutoClose(JIPipeAutoClosePairSet pairs, String text, int offset, char typed)` implementing the VS Code preconditions (next-character rule, bracket-balance check, no quote after a word character, token-context gating); `public static boolean shouldSkipOver(JIPipeAutoClosePairSet pairs, String text, int offset, char typed)`; `public static String computeEnterIndent(...)`; selection wrapping predicate. `JIPipeTypingFeelAdapter` installs document/action hooks on an `RSyntaxTextArea` (auto-close on typing an opener, skip-over on typing a closer, wrap selection, enter actions, electric closer reindent).

- [ ] **Step 1: Write the failing tests**

```java
package org.hkijena.jipipe.desktop.commons.components.editor;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AutoClosePairSetTest {

    @Test
    void parenthesisAutoClosesAtEndOfText() {
        var pairs = JIPipeAutoClosePairSet.forMimeType("text/expression");
        assertTrue(JIPipeTypingFeelAdapter.shouldAutoClose(pairs, "1 + ", 4, '('));
    }

    @Test
    void closerSkipsOverExistingCloser() {
        var pairs = JIPipeAutoClosePairSet.forMimeType("text/expression");
        assertTrue(JIPipeTypingFeelAdapter.shouldSkipOver(pairs, "()", 1, ')'));
        assertFalse(JIPipeTypingFeelAdapter.shouldSkipOver(pairs, "(", 1, ')'));
    }

    @Test
    void quoteNotClosedAfterWordChar() {
        var pairs = JIPipeAutoClosePairSet.forMimeType("text/expression");
        assertFalse(JIPipeTypingFeelAdapter.shouldAutoClose(pairs, "abc", 3, '"'));
        assertTrue(JIPipeTypingFeelAdapter.shouldAutoClose(pairs, "1 + ", 4, '"'));
    }

    @Test
    void openerDoesNotAutoCloseWhenNextCharIsWordChar() {
        var pairs = JIPipeAutoClosePairSet.forMimeType("text/expression");
        assertFalse(JIPipeTypingFeelAdapter.shouldAutoClose(pairs, "(x)", 0, '('));
    }

    @Test
    void pairSetsAreLanguageDefined() {
        assertEquals(JIPipeAutoClosePairSet.forMimeType("text/expression"), JIPipeAutoClosePairSet.forMimeType("text/x-jipipe-expression"));
        assertNotNull(JIPipeAutoClosePairSet.forMimeType("text/x-python"));
        assertNotNull(JIPipeAutoClosePairSet.forMimeType("text/x-opencl-src"));
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `mvn -q -pl jipipe-core test -Dtest=AutoClosePairSetTest`
Expected: compilation failure.

- [ ] **Step 3: Implement the adapter**

Per-language pair sets as data; precondition logic per the VS Code rules summarized in the investigation; document/action hooks in `JIPipeTypingFeelAdapter` installed by the factory. No pair-aware backspace (intentional). Keep the adapter independent of the settings section (the factory checks `autoCloseEnabled` before installing).

- [ ] **Step 4: Run tests**

Run: `mvn -q -pl jipipe-core test -Dtest=AutoClosePairSetTest,TypingFeelPreconditionTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/editor/JIPipeAutoClosePairSet.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/editor/JIPipeTypingFeelAdapter.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/editor/AutoClosePairSetTest.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/editor/TypingFeelPreconditionTest.java
git commit -m "feat(editor): VS Code-style typing feel adapter with per-language pair sets (#1124)"
```

---

### Task 7: Shared editor factory with live registry, theme and settings application

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/editor/JIPipeDesktopCodeEditorFactory.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/editor/JIPipeDesktopCodeEditorRole.java` (enum: INLINE_EXPRESSION, EXPRESSION, SCRIPT, CODE_EDITOR)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/editor/CodeEditorFactoryTest.java`

**Interfaces:**
- Consumes: Tasks 3-6 (settings, parser adapter, completion providers, typing-feel adapter), `ThemeUtils.applyThemeToCodeEditor`, `ThemeUtils.switchTheme`/`reapplyCurrentTheme`.
- Produces: `JIPipeDesktopCodeEditorFactory.create(JIPipeDesktopCodeEditorRole role, String mimeType, Set<JIPipeExpressionParameterVariableInfo> variables, JIPipeDesktopCodeEditorSettingsSupplier)` returning an `RSyntaxTextArea` subclass (configured per role: folding/mark-occurrences/whitespace/error-strip per settings + role; parser installed for expression roles; completion installed per settings; typing-feel installed per settings; theme applied; font from settings); `registerLive(Component)`/unregister on hierarchy removal; `refreshAll()` re-applies theme + settings to live editors; invoked from `ThemeUtils.reapplyCurrentTheme` (theme fix) and from settings changes.

- [ ] **Step 1: Write the failing test** (headless-safe parts only: no Swing peers)

```java
package org.hkijena.jipipe.desktop.commons.components.editor;

import org.hkijena.jipipe.JIPipe;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CodeEditorFactoryTest {

    @Test
    void expressionRoleInstallsParserAndNoAutoActivation() {
        JIPipe.ensureInstance();
        var area = JIPipeDesktopCodeEditorFactory.create(JIPipeDesktopCodeEditorRole.EXPRESSION, "text/expression",
                java.util.Set.of(), null);
        assertNotNull(area);
        assertFalse(area.getParserList() == null || area.getParserList().isEmpty(), "expression editors get the squiggle parser");
        assertFalse(area.getAutoIndentEnabled() && area.isAutoActivationEnabled(), "auto-activation must follow the setting (default off)");
    }

    @Test
    void fontFromSettingsIsApplied() {
        JIPipe.ensureInstance();
        var settings = org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopCodeEditorApplicationSettings.getInstance();
        String before = settings.getFontSize() + "";
        var area = JIPipeDesktopCodeEditorFactory.create(JIPipeDesktopCodeEditorRole.CODE_EDITOR, "text/x-python", java.util.Set.of(), null);
        assertEquals(settings.getFontSize(), area.getFont().getSize(), "font size comes from the code editor settings");
    }
}
```

(Adjust to the real public API of `RSyntaxTextArea` for the parser list field — e.g. keep a factory-side accessor if the field is private.)

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -q -pl jipipe-core test -Dtest=CodeEditorFactoryTest`
Expected: compilation failure.

- [ ] **Step 3: Implement the factory**

Role decides default feature set; settings override (whitespace/folding/mark-occurrences/error-strip/completion/auto-activation/auto-close/font family+size). Live registry keyed weakly; `refreshAll()` walks live editors applying theme + settings (the theme lifecycle fix: hook `ThemeUtils.reapplyCurrentTheme()` to call `JIPipeDesktopCodeEditorFactory.refreshAll()`); settings changes subscribe to the settings change event (follow the SettingsSheetBridge/change-reporting pattern). ErrorStrip added for EXPRESSION/SCRIPT/CODE_EDITOR roles (requires wrapping in a `RTextScrollPane` - expose `wrapWithErrorStrip` if needed; keep the create() return type as the text area and let callers use `createScrollPane(...)`). Auto-activation follows `completionAutoActivation` (default false); parameter assistance and TemplateCompletion are never enabled.

- [ ] **Step 4: Run tests**

Run: `mvn -q -pl jipipe-core test -Dtest=CodeEditorFactoryTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/editor/JIPipeDesktopCodeEditorFactory.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/editor/JIPipeDesktopCodeEditorRole.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/editor/CodeEditorFactoryTest.java
git commit -m "feat(editor): shared code editor factory with live theme and settings refresh (#1124)"
```

---

### Task 8: Migrate the editor surfaces to the factory (expression, script, code editor)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/expressions/ui/JIPipeExpressionDesktopParameterEditorUI.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/parameters/ui/api/JIPipeDesktopScriptParameterEditorUI.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/codeeditor/JIPipeDesktopCodeEditorRSyntaxTextEditorUI.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/codeeditor/JIPipeDesktopCodeEditorUI.java` (if it constructs the surface)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/editor/ScriptEditorMigrationTest.java`

**Interfaces:**
- Consumes: Task 7 factory; existing script parameter (`JIPipeScriptParameter.getMimeType()`, `getLanguage()`), expression variables loading in the expression editor UI.
- Produces: script/code editors use factory plain `RSyntaxTextArea` (no `CustomEditorPane`); the ImageJ macro token maker resolves for `text/ijm`; expression editor uses the factory with its loaded variables (completion + squiggles + typing feel); context menu gets "Insert variable" (expression roles).

- [ ] **Step 1: Write the failing test**

```java
package org.hkijena.jipipe.desktop.commons.components.editor;

import org.fife.ui.rsyntaxtextarea.TokenMakerFactory;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ScriptEditorMigrationTest {

    @Test
    void ijmTokenMakerResolves() {
        org.hkijena.jipipe.JIPipe.ensureInstance();
        assertNotNull(TokenMakerFactory.getDefaultInstance().getTokenMaker("text/ijm"));
        assertNotNull(TokenMakerFactory.getDefaultInstance().getTokenMaker("text/x-python"));
    }
}
```

(OpenCL is Task 9; this task's test covers ijm + python only.)

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -q -pl jipipe-core test -Dtest=ScriptEditorMigrationTest`
Expected: FAIL (the ijm token maker resolves only while the scijava editor pane is on the classpath/registered; confirm the real failure - if it passes already, the migration risk it pins is elsewhere: then pin the script surface construction instead, e.g. assert the migrated surface no longer uses `CustomEditorPane`).

- [ ] **Step 3: Migrate the surfaces**

`JIPipeDesktopScriptParameterEditorUI`: replace `CustomEditorPane` construction with factory create(SCRIPT, code.getMimeType(), ...); drop `getContext().inject(textArea)` and the `setLanguage` call (language/syntax style via mime type; verify script-language-specific behavior that depended on `setLanguage` - search usages); keep tab size 4 (set by the factory for SCRIPT role). `JIPipeDesktopCodeEditorRSyntaxTextEditorUI`: same replacement. `JIPipeExpressionDesktopParameterEditorUI`: use factory with variables + `JIPipeDesktopCodeEditorRole.EXPRESSION`; keep the existing builder button and document wiring; add the "Insert variable" context-menu item (inserts the selected variable name at the caret; list from the loaded variables). `JIPipeDesktopCodeEditorUI`: check whether it constructs a custom editor component and migrate.

- [ ] **Step 4: Run tests**

Run: `mvn -q -pl jipipe-core test -Dtest=ScriptEditorMigrationTest` and `mvn -q -pl jipipe-core test -Dtest=*Script*Test,*Expression*Test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/plugins/expressions/ui/JIPipeExpressionDesktopParameterEditorUI.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/plugins/parameters/ui/api/JIPipeDesktopScriptParameterEditorUI.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/codeeditor/JIPipeDesktopCodeEditorRSyntaxTextEditorUI.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/editor/ScriptEditorMigrationTest.java
git commit -m "refactor(editor): script, expression and code editor surfaces use the shared factory (#1124)"
```

---

### Task 9: OpenCL highlighting mapping

**Files:**
- Modify: the token maker mapping registration point (search `TokenMakerFactory` / `registerSyntaxStyle` / `JIPipeExpressionEvaluatorSyntaxTokenMaker` registrations)
- Test: extend `ScriptEditorMigrationTest` with `openclTokenMakerResolves`

**Interfaces:**
- Consumes: `TokenMakerFactory.getDefaultInstance().getTokenMaker("text/x-opencl-src")` currently returns an error token maker or null.
- Produces: `text/x-opencl-src` mapped to a C-like token maker (e.g. `CTokenMaker`; check what RSTA ships for C/CPP).

- [ ] **Step 1: Add the failing assertion**

Add to `ScriptEditorMigrationTest`:

```java
@Test
void openclTokenMakerResolves() {
    org.hkijena.jipipe.JIPipe.ensureInstance();
    var mk = org.fife.ui.rsyntaxtextarea.TokenMakerFactory.getDefaultInstance().getTokenMaker("text/x-opencl-src");
    assertNotNull(mk, "OpenCL kernels must highlight (C-like mapping)");
    org.fife.ui.rsyntaxtextarea.TokenMakerFactory.getDefaultInstance().getTokenMaker("text/plain"); // baseline control
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -q -pl jipipe-core test -Dtest=ScriptEditorMigrationTest#openclTokenMakerResolves`
Expected: FAIL (null or error token maker).

- [ ] **Step 3: Register the mapping**

Register `text/x-opencl-src` -> the C-like token maker at the existing keySet registration point (read `TokenMakerFactory.getDefaultInstance()` usage in the codebase for the pattern; e.g. a `JIPipeTokenMakerRegistration` or the factory's key set). Verify CLIJ kernels (`OpenCLKernelScript`) use mime `text/x-opencl-src`.

- [ ] **Step 4: Run tests**

Run: `mvn -q -pl jipipe-core test -Dtest=ScriptEditorMigrationTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add -A
git commit -m "feat(editor): OpenCL kernel highlighting via C-like token maker mapping (#1124)"
```

---

### Task 10: Documentation, screenshots, full verification

**Files:**
- Modify: `docs/investigations/1124-code-editor/investigation.md` (mark the delivered roadmap items), `docs/superpowers/specs/2026-12-16-rsta-editor-modernization-design.md` (implementation notes if any ruling shifted).

**Interfaces:**
- Consumes: all prior tasks.
- Produces: verified branch ready for MR.

- [ ] **Step 1: Screenshot pass (temporary driver mode)**

Use the existing `UITestScreenshotDriver` with a TEMPORARY mode rendering: the expression editor with a squiggle (invalid expression), the completion popup (Ctrl+Space) and the signature-help tooltip, the script editor with folding/whitespace/ErrorStrip, the code editor, the new settings section. Save PNGs under `/tmp/opencode/1124-editor/`; review them; delete the mode before commit.

- [ ] **Step 2: Full reactor test run (background, monitored)**

Run: `mvn clean test` in the background with completion notification (AGENTS.md 2026-12-16); on completion read the totals.
Expected: BUILD SUCCESS; record totals.

- [ ] **Step 3: Deferred-minors check**

Resolve every deferred minor from Tasks 1-9 before the MR (AGENTS.md rule 2); anything left needs a stated reason + tracked issue.

- [ ] **Step 4: Update investigation doc + commit**

Mark roadmap items A-E delivered (with the MR ref), keep the re-derivation note for the verbatim port spec.

```bash
git add docs/investigations/1124-code-editor/investigation.md
git commit -m "docs(#1124): mark the delivered modernization roadmap items"
```

- [ ] **Step 5: Hand off to the user**

Report what changed, the screenshot paths, and what to verify by eye in the running app: inline expression editors (Ctrl+Space completion, squiggles, typing `(` for signature help, auto-close pairs), script editors (folding, whitespace, ErrorStrip, no scijava pane), the settings section, theme switch on an open editor. Then the MR (milestone 13, semver::minor) after the user's verification.
