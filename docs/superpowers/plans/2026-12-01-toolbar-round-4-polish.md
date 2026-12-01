# Toolbar UX Round 4 (Eye-Pass Polish) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement the three round-4 eye-pass fixes: 25x25 wrapped icon-only controls (uniform toggle highlights), the zoom control's control border, and mockup-accurate group separator padding.

**Architecture:** One polish task touches the toolbar package and the zoom component; one verification task produces the evidence. No solver logic changes (only the separator width constant it already consumes).

**Tech Stack:** Java 21, Swing, Maven multi-module, JUnit 5 (jipipe-core).

**Spec:** `docs/superpowers/specs/2026-11-29-dynamic-toolbar-design.md`, section "UX rulings round 4 (2026-12-01, eye-pass feedback; binding amendments)". The plan argues from that section; executors read both.

## Global Constraints

- Java 21; offline Maven only: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -o ...` (the "No Duplicate Classes Allowed!" enforcer output about ACP package-info classes is pre-existing and non-fatal)
- No em or en dashes anywhere (code, comments, Javadoc, strings); plain hyphens only
- Measured sizes, never text-derived sizes; 25 px and the separator padding are fixed convention/mockup constants (pure gaps or convention sizes)
- No Swing structure tests: peer-free contracts only; the human verifies rendering by eye
- Behavior parity for everything not covered by the rulings
- Commit subjects carry `(#1400)`

## Review Focus

1. The wrap-path sizing rule must trigger ONLY for icon-only buttons (blank text + non-null icon): wrapped check boxes, the zoom status button (text), combos, labeled controls, and the zoom control panel keep today's height-only normalization. Pinned by the Task 1 tests.
2. The separator's painted line must sit centered in its padding (5 px each side), not hug one edge, in BOTH the INLINE BoxLayout row and the PANEL wrap row. The panel separator is sized from the same constant the solver budgets - pinned by the Task 1 test; centering is an eye-pass item.
3. The zoom control's border must not fight the toolbar height contract: the component's preferred height grows past the measured standard, so height normalization becomes a no-op there - nothing clips. Eye-pass item.

---

### Task 1: 25x25 wrapped controls, zoom control border, separator padding

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarAction.java` (`existingControl`, ~line 449)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBar.java` (`GROUP_SEPARATOR_WIDTH` ~line 65, `createGroupSeparator` ~line 557, PANEL separator sizing ~line 262)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/zoom/JIPipeDesktopZoomControlUI.java` (`initialize`)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarActionPresentationTest.java`

**Interfaces:**
- Consumes: `UIUtils.makeButtonFlatWithSize(button, 25, 3)`, `UIUtils.createControlBorder()` (both existing); the mockup's separator spacing `margin: 0 5px`.
- Produces (for Task 2 / future rounds): `existingControl` sizing rule (below); `GROUP_SEPARATOR_WIDTH = 1 + 2 * SEPARATOR_MARGIN` with `SEPARATOR_MARGIN = 5`; `createGroupSeparator` becomes package-private (test reachability).

**Presentation rules (binding):**

- `existingControl`: a wrapped control is "icon-only" when it is an `AbstractButton` whose text is null or blank AND whose icon is non-null. Such controls get `UIUtils.makeButtonFlatWithSize(control, 25, 3)` (preferred/minimum/maximum 25x25, empty border 3) and skip `normalizeHeight` (they are at the convention, like the factory-created fixed buttons). Every other control keeps today's behavior (`normalizeHeight` only). BEFORE implementing, check how the expanded wrappers decorate their items (`Group.fillExpandedWrapper` / the wrapper panels): if the wrapper adds borders or fills around item components, decide whether the 25x25 box is set on the control or the wrapper so the button fills its 25x25 area; record the choice in a code comment. Javadoc the rule on `existingControl`: wrapped icon-only buttons join the 25x25 convention so their selected/pressed highlights match the factory buttons.
- `createGroupSeparator`: replace the bare `JSeparator` with a deterministic `JPanel` whose border is a compound of `EmptyBorder(4, 5, 4, 5)` (the mockup's 5 px horizontal margin plus a 4 px vertical inset) and a `MatteBorder(0, 1, 0, 0, <line color>)` painting the 1 px vertical line inset by the padding, with the line color from `UIUtils.getControlBorderColor()`. Preferred size `(GROUP_SEPARATOR_WIDTH, 1)`, maximum size `(GROUP_SEPARATOR_WIDTH, Integer.MAX_VALUE)` so the INLINE BoxLayout row stretches it to the row height; the PANEL sizing at ~line 262 (`new Dimension(GROUP_SEPARATOR_WIDTH, rowHeight)`) is unchanged and now matches the painted width exactly.
- `GROUP_SEPARATOR_WIDTH` becomes `11` (`1 + 2 * SEPARATOR_MARGIN`, `SEPARATOR_MARGIN = 5`), documented as the mockup's separator margin; widen it to package-private so the presentation test can pin the solver-budget/separator coupling. Update the comment at ~line 62 that currently says "in front of every row entry" if the PANEL wording drift bothers the diff - keep it accurate.
- `JIPipeDesktopZoomControlUI.initialize()`: `setBorder(BorderFactory.createCompoundBorder(UIUtils.createControlBorder(), BorderFactory.createEmptyBorder(2, 3, 2, 3)))` as the first statement, with a one-line comment (regains the old canvas zoom panel's grouped look).

- [ ] **Step 1: Write the failing tests** in `JIPipeDesktopToolBarActionPresentationTest`:

```java
@Test
void wrappedIconOnlyControlsJoinThe25x25Convention() {
    JToggleButton toggle = new JToggleButton(JIPipe.RESOURCES.getIcon16("data-types/roi.png"));
    JIPipeDesktopToolBarAction.toggle(toggle);
    assertEquals(25, toggle.getPreferredSize().width);
    assertEquals(25, toggle.getPreferredSize().height);
    assertEquals(25, toggle.getMaximumSize().width);
    assertEquals(25, toggle.getMaximumSize().height);
}

@Test
void wrappedTextBearingControlsKeepTheirNaturalWidth() {
    JCheckBox check = new JCheckBox("Show guide lines", true);
    JIPipeDesktopToolBarAction.checkBox(check);
    assertTrue(check.getPreferredSize().width > 25);
    JButton status = new JButton("25%");                       // the zoom status shape: text, no icon
    JIPipeDesktopToolBarAction.indicator(status);
    assertTrue(status.getMaximumSize().width > 25);            // not pinned to the 25x25 box
}

@Test
void groupSeparatorWidthMatchesTheSolverBudgetConstant() {
    JComponent separator = JIPipeDesktopToolBar.createGroupSeparator();
    assertEquals(JIPipeDesktopToolBar.GROUP_SEPARATOR_WIDTH, separator.getPreferredSize().width);
    assertEquals(11, JIPipeDesktopToolBar.GROUP_SEPARATOR_WIDTH);
}
```

(If `GROUP_SEPARATOR_WIDTH` or `createGroupSeparator` cannot be reached from the test package at their current visibility, widen to package-private - they are the API the test pins.)

- [ ] **Step 2: Run the toolbar tests to verify the new ones fail**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest='JIPipeDesktopToolBar*Test' -DfailIfNoTests=false`
Expected: the wrapped-toggle test fails (20 px preferred today) and the separator test fails (width 1 today)

- [ ] **Step 3: Implement the presentation rules** per the binding block above.

- [ ] **Step 4: Run the toolbar tests to verify they pass**, plus the zoom control test

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest='JIPipeDesktopToolBar*Test,JIPipeDesktopZoomControlUITest' -DfailIfNoTests=false`
Expected: PASS (existing tests updated only if they pinned the 1 px separator or a wrapped control's old size)

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/ \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/zoom/JIPipeDesktopZoomControlUI.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarActionPresentationTest.java
git commit -m "fix(#1400): 25x25 wrapped icon-only controls, zoom control border, mockup separator padding"
```

---

### Task 2: Verification and close-out

**Files:** none (verification only). The controller handles the push and the work-item handoff note.

**Interfaces:** Consumes Task 1; produces verification evidence.

- [ ] **Step 1: Full core suite**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test`
Expected: 0 failures, 2 pre-existing skips

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -o compile -DskipTests` (timeout 600000 ms, never abort mid-run)
Expected: BUILD SUCCESS

- [ ] **Step 2: Xvfb screenshot pass**

Run the `UITestScreenshotDriver` modes `toolbar` and `panel-toolbars` under `xvfb-run -a` (the invocation that worked in round 3 - see `.superpowers/sdd/2026-12-01-toolbar-round-3-ux/task-5-report.md` for the classpath assembly; write PNGs to `.superpowers/sdd/2026-12-01-toolbar-round-4-polish/screenshots/`). Inspect for: uniform 25x25 toggles (their toggled highlight matching the pressed highlight's rounded rect), padded separators (visible air around the group lines in both modes), the bordered zoom control. If Xvfb is unavailable, skip and note it for the eye pass.

- [ ] **Step 3: Report**

No commit. Report the suite numbers and screenshot findings; the controller pushes and posts the handoff note.
