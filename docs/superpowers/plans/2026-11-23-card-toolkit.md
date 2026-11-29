# Card Toolkit Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** One reusable, Bootstrap-like card toolkit (`JIPipeDesktopCard` + `JIPipeDesktopCardGrid`) replacing the three hand-rolled card layouts (AI store capabilities, AI store agents, project overview tips).

**Architecture:** `JIPipeDesktopCard` is a scaffold with header (icon + title + optional subtitle), body (wrapping text or arbitrary component), footer (chip/buttons, top separator). `JIPipeDesktopCardGrid` is a panel with a custom `LayoutManager2` that computes columns from its own width, gives every card in a row equal width and the row's max height, and collapses CARD mode to LIST rows when fewer than two columns fit. Mode defaults are set per section; the host rebuilds grids on state change exactly as it rebuilds its page today.

**Tech Stack:** Java 21, Swing, JIPipe theme system (`ThemeUtils`), JUnit 5 (headless layout-math tests only).

**Spec:** `docs/superpowers/specs/2026-11-23-card-toolkit-design.md` (including its "Builder-check resolutions" section - the plan argues from it).

## Global Constraints

- No em dashes or en dashes (U+2014/U+2013) anywhere in code, Javadoc, comments, or strings; use a hyphen, colon, comma, or period.
- Never hardcode sizes that depend on rendered text; measure (`FontMetrics`, preferred sizes, height-for-width).
- Toolkit classes live in `org.hkijena.jipipe.desktop.commons.components.panels`.
- Theme colors at build time via `ThemeUtils.getCurrentStyle()` / `UIManager`, like the existing cards; chips stay their hosts' responsibility (the existing `Chip` components are reused).
- Test policy: no Swing interaction/structure tests; headless JUnit tests only for the layout math and the prompt generator; the user verifies rendering by eye.
- Java 21; build with `mvn -pl jipipe-core`; run tests with `mvn test -pl jipipe-core -Dtest=...`.

## Review Focus

- A description containing one very long unbreakable word at a narrow column: the wrapping body must grow in height, never overflow horizontally. Pinned by the wrapping test in Task 2.
- A pane too narrow for two columns (e.g. ~500 px): CARD sections degrade to LIST rows with actions still right-aligned and visible. Pinned by the collapse tests in Task 3.
- Empty sections (no capabilities, no tips): hosts skip the grid; an empty grid must not throw and must have zero preferred size. Pinned by the empty-grid test in Task 3.
- Dark theme: card border, header title, and body text colors come from `ThemeUtils.getCurrentStyle()`/`UIManager`; chips keep their semantic pairs. User verifies by eye (no Swing test per policy).
- Grid inside the settings tab's rebuild cycle: the grid holds no listeners and owns no state, so a rebuild cannot leak. User verifies by eye.

---

### Task 1: Combined MCP prompt

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpMcpPromptGenerator.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpMcpPromptGeneratorTest.java`

**Interfaces:**
- Produces: `public static String combined(String url, List<String> command, String token, String tokenFilePath)` - one prompt with both transport options; the agent picks. Task 4 consumes it.

- [ ] **Step 1: Write the failing test**

Add to `AcpMcpPromptGeneratorTest`:

```java
@Test
void combinedPromptNamesBothTransportsAndLetsTheAgentChoose() {
    List<String> command = List.of("java", "-jar", "proxy.jar", "--url", "http://127.0.0.1:8781/mcp");
    String p = AcpMcpPromptGenerator.combined("http://127.0.0.1:8781/mcp", command, "secret", "/home/user/.jipipe/mcp/token");
    // Both options present, HTTP preferred (named first), agent chooses.
    assertTrue(p.contains("streamable HTTP"));
    assertTrue(p.contains("http://127.0.0.1:8781/mcp"));
    assertTrue(p.contains("Authorization: Bearer secret"));
    assertTrue(p.contains("stdio"));
    assertTrue(p.contains("--token-file"));
    assertTrue(p.contains("/home/user/.jipipe/mcp/token"));
    assertTrue(p.contains("list_operations"));
    assertTrue(p.toLowerCase().contains("choose") || p.toLowerCase().contains("pick"),
            "the prompt tells the agent to pick a transport: " + p);
    assertTrue(p.indexOf("streamable HTTP") < p.indexOf("stdio child process"),
            "HTTP is the preferred (first) option");
}

@Test
void combinedPromptOmitsAbsentSecrets() {
    List<String> command = List.of("java", "-jar", "proxy.jar");
    String p = AcpMcpPromptGenerator.combined("http://127.0.0.1:8781/mcp", command, "  ", null);
    assertFalse(p.contains("Bearer"));
    assertFalse(p.contains("--token-file"));
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn test -pl jipipe-core -Dtest=AcpMcpPromptGeneratorTest`
Expected: FAIL - `combined` does not exist (compile error).

- [ ] **Step 3: Implement `combined` in `AcpMcpPromptGenerator`**

Compose from the existing private pieces: an intro sentence ("Add a JIPipe MCP server. Choose whichever of the following transports your client supports."), then the HTTP option (reuse the `http()` body's sentences for url + optional Authorization header), then the stdio fallback (reuse the `stdio()` body's sentences for the command JSON + optional token-file explanation). Restructure `http()` and `stdio()` into private fragment builders (`httpOption(url, token)`, `stdioOption(command, tokenFilePath)`) that both the public single-transport methods and `combined()` share, so the rules (blank token omitted, token only by file path in stdio) stay in one place. Do not change the existing public methods' output text (their tests pin it).

- [ ] **Step 4: Run test to verify it passes**

Run: `mvn test -pl jipipe-core -Dtest=AcpMcpPromptGeneratorTest`
Expected: PASS (all tests in the class, old and new).

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpMcpPromptGenerator.java jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpMcpPromptGeneratorTest.java
git commit -m "feat(#1376): the combined MCP attach prompt (both transports, agent picks)"
```

---

### Task 2: JIPipeDesktopCard scaffold

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/panels/JIPipeDesktopCard.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/panels/JIPipeDesktopCardTest.java`

**Interfaces:**
- Produces (Task 3+ consumes):
  - `public JIPipeDesktopCard()`
  - `public void setHeader(Icon icon, String title)` / `public void setHeader(Icon icon, String title, String subtitle)` (icon/subtitle may be null)
  - `public void setBodyText(String text)` - wrapping read-only text area body (`UIUtils.createReadonlyBorderlessTextArea`, line + word wrap)
  - `public void setBody(JComponent body)` - arbitrary body, replaces any previous
  - `public void addFooterComponent(Component component)` - appends to the footer row (left-aligned, top separator in CARD mode)
  - `public void setEffectiveMode(JIPipeDesktopCardGrid.Mode mode)` - package-private; the grid calls it; re-parents the shared blocks between the column (CARD) and row (LIST) internal layouts
  - `public int getPreferredHeight(int width)` - height-for-width, used by the grid; `getPreferredSize()` delegates with the natural width

- [ ] **Step 1: Write the failing test**

```java
class JIPipeDesktopCardTest {

    private static String longText() {
        return "MCP service exposing JIPipe operations to agents and a very long unbreakablewordthatmustnotoverflowthecontainerwithoutwrappinginsomeway";
    }

    @Test
    void bodyTextCardIsTallerAtNarrowWidthThanAtWideWidth() {
        JIPipeDesktopCard card = new JIPipeDesktopCard();
        card.setHeader(null, "MCP");
        card.setBodyText(longText());
        int narrow = card.getPreferredHeight(220);
        int wide = card.getPreferredHeight(600);
        assertTrue(narrow > wide, "narrow " + narrow + " must exceed wide " + wide);
    }

    @Test
    void unbreakableLongWordStillGrowsTheHeightWithoutNegativeSize() {
        JIPipeDesktopCard card = new JIPipeDesktopCard();
        card.setBodyText("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        int height = card.getPreferredHeight(120);
        assertTrue(height > 0);
        // Larger than the same card with a short text at the same width.
        JIPipeDesktopCard shortCard = new JIPipeDesktopCard();
        shortCard.setBodyText("ok");
        assertTrue(height >= shortCard.getPreferredHeight(120));
    }

    @Test
    void headerSubtitleAndFooterAffectTheHeight() {
        JIPipeDesktopCard plain = new JIPipeDesktopCard();
        plain.setHeader(null, "Title");
        JIPipeDesktopCard withSubtitle = new JIPipeDesktopCard();
        withSubtitle.setHeader(null, "Title", "1.0.5");
        JIPipeDesktopCard withFooter = new JIPipeDesktopCard();
        withFooter.setHeader(null, "Title");
        withFooter.addFooterComponent(new JLabel("Ready"));
        assertTrue(withSubtitle.getPreferredHeight(400) > plain.getPreferredHeight(400));
        assertTrue(withFooter.getPreferredHeight(400) > plain.getPreferredHeight(400));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn test -pl jipipe-core -Dtest=JIPipeDesktopCardTest`
Expected: FAIL - class does not exist (compile error).

- [ ] **Step 3: Implement `JIPipeDesktopCard`**

Structure: the card root carries the chrome border (`BorderFactory.createCompoundBorder(line border in `ThemeUtils.getCurrentStyle().getBorderColor()`, empty padding 10)`). Inside, two interchangeable content containers built once and re-parented into by `setEffectiveMode`:
- CARD container: `BoxLayout(Y_AXIS)` - header block (horizontal: optional icon label + bold title label; optional subtitle label below in muted color), body (default: nothing), footer row (`FlowLayout(LEFT, 8, 0)`, `MatteBorder(1,0,0,0)` in a muted border color) - the footer container is created lazily on the first `addFooterComponent` so a footer-less card shows no separator.
- LIST container: `BorderLayout(12, 0)` - header block `WEST`, body `CENTER`, footer `EAST` re-wrapped in a `FlowLayout(RIGHT, 8, 0)` panel without the top separator.
`setEffectiveMode` re-parents the three shared blocks (Swing `add` moves a component), swaps the active container, and clears the other reference's children. Mode CARD is the default.
`getPreferredHeight(int width)`: border insets + measured block heights for the active layout (CARD: header pref height + body height measured at (width - insets - 0) + footer pref height + the gaps; LIST: max of the three block heights at the available widths). Body height for the wrapping text area: `textArea.setSize(availableWidth, Short.MAX_VALUE)` then `getPreferredSize().height`, then restore size (the ThinkingRow pattern). `getPreferredSize()` = `getPreferredHeight(naturalWidth)` where naturalWidth = sum of the blocks' own preferred widths.

- [ ] **Step 4: Run test to verify it passes**

Run: `mvn test -pl jipipe-core -Dtest=JIPipeDesktopCardTest`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/panels/JIPipeDesktopCard.java jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/panels/JIPipeDesktopCardTest.java
git commit -m "feat(#1376): the JIPipeDesktopCard scaffold (header, wrapping body, footer, card/list layouts)"
```

---

### Task 3: JIPipeDesktopCardGrid with the responsive layout manager

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/panels/JIPipeDesktopCardGrid.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/panels/JIPipeDesktopCardGridLayoutTest.java`

**Interfaces:**
- Consumes: `JIPipeDesktopCard` (Task 2), `JIPipeDesktopCardGrid.Mode` defined here.
- Produces (Tasks 4-6 consume):
  - `public enum Mode { CARD, LIST }` (nested in the grid)
  - `public JIPipeDesktopCardGrid()`
  - `public void setMode(Mode mode)` (default CARD) / `public Mode getMode()`
  - `public void setMinCardWidth(int minCardWidth)` (default 260)
  - `public void setColumns(int columns)` (0 = auto; > 0 = upper bound)
  - `public void setForceVertical(boolean forceVertical)` (default false)
  - `public void setUniformHeight(boolean uniformHeight)` (default false)
  - `public void setGaps(int hgap, int vgap)` (default 12, 12)
  - `public void addCard(JIPipeDesktopCard card)` / `public void removeCard(JIPipeDesktopCard card)` / `public void removeAllCards()`
  - package-private static pure functions, for the tests: `static int columnCount(int availableWidth, int minCardWidth, int hgap, int columnsUpperBound, boolean forceVertical)` and `static JIPipeDesktopCardGrid.Mode effectiveMode(Mode requested, boolean forceVertical, int columnCount)`

- [ ] **Step 1: Write the failing tests**

```java
class JIPipeDesktopCardGridLayoutTest {

    private static JIPipeDesktopCard card(String title, String text) {
        JIPipeDesktopCard card = new JIPipeDesktopCard();
        card.setHeader(null, title);
        card.setBodyText(text);
        return card;
    }

    @Test
    void columnCountFollowsTheMinWidthFormula() {
        // minCardWidth 260, hgap 12: two cards need 260*2 + 12 = 532 px.
        assertEquals(1, JIPipeDesktopCardGrid.columnCount(531, 260, 12, 0, false));
        assertEquals(2, JIPipeDesktopCardGrid.columnCount(532, 260, 12, 0, false));
        assertEquals(3, JIPipeDesktopCardGrid.columnCount(804, 260, 12, 0, false));
        // The upper bound caps the count.
        assertEquals(2, JIPipeDesktopCardGrid.columnCount(900, 260, 12, 2, false));
        // At least one column, even at absurd widths.
        assertEquals(1, JIPipeDesktopCardGrid.columnCount(50, 260, 12, 0, false));
        // Forced vertical always renders one column.
        assertEquals(1, JIPipeDesktopCardGrid.columnCount(900, 260, 12, 0, true));
    }

    @Test
    void cardModeCollapsesToListBelowTwoColumns() {
        assertEquals(JIPipeDesktopCardGrid.Mode.LIST,
                JIPipeDesktopCardGrid.effectiveMode(JIPipeDesktopCardGrid.Mode.CARD, false, 1));
        assertEquals(JIPipeDesktopCardGrid.Mode.CARD,
                JIPipeDesktopCardGrid.effectiveMode(JIPipeDesktopCardGrid.Mode.CARD, false, 2));
        // Forced vertical stays a (single-column) card grid.
        assertEquals(JIPipeDesktopCardGrid.Mode.CARD,
                JIPipeDesktopCardGrid.effectiveMode(JIPipeDesktopCardGrid.Mode.CARD, true, 1));
        // LIST never upgrades.
        assertEquals(JIPipeDesktopCardGrid.Mode.LIST,
                JIPipeDesktopCardGrid.effectiveMode(JIPipeDesktopCardGrid.Mode.LIST, false, 3));
    }

    @Test
    void gridGivesRowCardsEqualWidthAndEqualHeight() {
        JIPipeDesktopCardGrid grid = new JIPipeDesktopCardGrid();
        grid.setMinCardWidth(260);
        grid.setGaps(12, 12);
        JIPipeDesktopCard a = card("A", "short");
        JIPipeDesktopCard b = card("B", "a considerably longer body text that needs several lines when wrapped at moderate widths to make the row taller than its neighbor");
        grid.addCard(a);
        grid.addCard(b);
        grid.addCard(card("C", "medium body text"));
        grid.setSize(804, 10);
        grid.doLayout();
        assertEquals(JIPipeDesktopCardGrid.Mode.CARD, grid.getMode());
        // Three equal columns of width (804 - 24) / 3 = 260.
        assertEquals(260, a.getWidth());
        assertEquals(260, b.getWidth());
        assertEquals(a.getHeight(), b.getHeight(), "equal row height");
        assertTrue(b.getHeight() > a.getPreferredSize().height, "the taller card drives the row");
    }

    @Test
    void gridCollapsesToListWhenTooNarrow() {
        JIPipeDesktopCardGrid grid = new JIPipeDesktopCardGrid();
        grid.setMinCardWidth(260);
        grid.addCard(card("A", "one"));
        grid.addCard(card("B", "two"));
        grid.setSize(500, 10);
        grid.doLayout();
        assertEquals(JIPipeDesktopCardGrid.Mode.LIST, grid.getMode());
        // One card per row at full width, stacked.
        assertEquals(500, grid.getComponent(0).getWidth());
        assertEquals(500, grid.getComponent(1).getWidth());
        assertTrue(grid.getComponent(0).getY() + grid.getComponent(0).getHeight()
                <= grid.getComponent(1).getY());
    }

    @Test
    void listModeAlwaysStacksFullWidthRows() {
        JIPipeDesktopCardGrid grid = new JIPipeDesktopCardGrid();
        grid.setMode(JIPipeDesktopCardGrid.Mode.LIST);
        grid.addCard(card("A", "one"));
        grid.addCard(card("B", "two"));
        grid.setSize(900, 10);
        grid.doLayout();
        assertEquals(900, grid.getComponent(0).getWidth());
        assertEquals(900, grid.getComponent(1).getWidth());
    }

    @Test
    void uniformHeightMakesAllRowsAsTallAsTheTallestCard() {
        JIPipeDesktopCardGrid grid = new JIPipeDesktopCardGrid();
        grid.setMinCardWidth(260);
        grid.setUniformHeight(true);
        JIPipeDesktopCard shortFirstRow = card("A", "one line");
        JIPipeDesktopCard tallSecondRow = card("B", "a considerably longer body text that needs several lines when wrapped at moderate widths so its row is taller than the first row's cards");
        grid.addCard(shortFirstRow);
        grid.addCard(tallSecondRow);
        grid.addCard(card("C", "another one line card"));
        grid.setSize(532, 10);
        grid.doLayout();
        // Two rows of two columns: the first row's card is as tall as the
        // second row's driving card.
        assertEquals(tallSecondRow.getHeight(), shortFirstRow.getHeight());
    }

    @Test
    void emptyGridHasZeroPreferredSizeAndDoesNotThrow() {
        JIPipeDesktopCardGrid grid = new JIPipeDesktopCardGrid();
        grid.setSize(400, 10);
        grid.doLayout();
        assertEquals(0, grid.getPreferredSize().width);
        assertEquals(0, grid.getPreferredSize().height);
    }

    @Test
    void preferredSizeInsideAViewportUsesTheViewportWidth() {
        JIPipeDesktopCardGrid grid = new JIPipeDesktopCardGrid();
        grid.setMinCardWidth(260);
        for (int i = 0; i < 6; i++) {
            grid.addCard(card("Card " + i, "body text " + i));
        }
        JScrollPane scrollPane = new JScrollPane(grid,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPane.setSize(600, 400);
        scrollPane.doLayout();
        // 600 px viewport fits two columns of 260 + one gap of 12 = 532 <= 600;
        // three rows of cards must make the grid taller than the viewport.
        assertTrue(grid.getPreferredSize().height > 400, "vertical content, height " + grid.getPreferredSize().height);
        assertTrue(grid.getPreferredSize().width <= 600, "no horizontal overflow");
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn test -pl jipipe-core -Dtest=JIPipeDesktopCardGridLayoutTest`
Expected: FAIL - class does not exist (compile error).

- [ ] **Step 3: Implement `JIPipeDesktopCardGrid`**

A `JPanel` with a private `LayoutManager2` (opaque false). Behavior:
- `columnCount(availableWidth, minCardWidth, hgap, columnsUpperBound, forceVertical)`: `forceVertical ? 1 : max(1, min(columnsUpperBound > 0 ? columnsUpperBound : Integer.MAX_VALUE, (availableWidth + hgap) / (minCardWidth + hgap)))`.
- `effectiveMode(requested, forceVertical, columnCount)`: LIST stays LIST; CARD with `columnCount < 2` and not forced collapses to LIST; otherwise CARD.
- Before measuring (in `preferredLayoutSize` and `layoutContainer`), compute `availableWidth` = the grid's own width if > 0, else the enclosing `JViewport`'s width when the grid's parent chain has one (the `JIPipeDesktopWrapLayout` pattern), and set every card's effective mode from `effectiveMode(...)`.
- CARD layout: chunk the cards into rows of `columnCount`; `colW = (availableWidth - (cols - 1) * hgap) / cols`; row height = `max(card.getPreferredHeight(colW))` (or the max over ALL cards first when `uniformHeight`); position each card; advance y by row height + vgap.
- LIST layout: each card at full `availableWidth`, height = its `getPreferredHeight(availableWidth)`.
- `preferredLayoutSize`: width = the resolved available width (viewport or current, else the single-row sum as the fallback), height = the computed stack height; an empty grid reports 0x0.
- The grid never scrolls horizontally: hosts put it in `JScrollPane(..., HORIZONTAL_SCROLLBAR_NEVER)`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `mvn test -pl jipipe-core -Dtest='JIPipeDesktopCardGridLayoutTest,JIPipeDesktopCardTest'`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/panels/JIPipeDesktopCardGrid.java jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/panels/JIPipeDesktopCardGridLayoutTest.java
git commit -m "feat(#1376): the responsive card grid (card/list modes, min-width columns, auto-collapse)"
```

---

### Task 4: Capability cards onto the grid, single copy button

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopCapabilityCard.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopAISettingsStorePage.java` (the `cardsSection` method and the class Javadoc's grid paragraph)

**Interfaces:**
- Consumes: `JIPipeDesktopCard`/`JIPipeDesktopCardGrid` (Tasks 2-3), `AcpMcpPromptGenerator.combined` (Task 1).
- Produces: `JIPipeDesktopCapabilityCard extends JIPipeDesktopCard` with the same constructor signature `(JIPipeDesktopWorkbench, JIPipeCapability, JIPipeCapabilityQuery, Runnable)`; the store page adds them to a `JIPipeDesktopCardGrid`.

- [ ] **Step 1: Rebuild `JIPipeDesktopCapabilityCard` on the scaffold**

Keep the class name, constructor signature, chip color helpers, action factory, and the endpoint/token helpers. Change the superclass to `JIPipeDesktopCard` and replace the hand-built GridBag rows with: `setHeader(icon, capability.getName())`, `setBodyText(description)`, footer = the existing measured `Chip` + the action button; for `ai:mcp` when AVAILABLE, one footer button "Copy instructions for agent" whose handler copies `AcpMcpPromptGenerator.combined(mcpEndpointUrl(), MCPStdioProxyMain.buildLaunchCommand(mcpEndpointUrl()), mcpTokenOrNull(), mcpTokenFilePathOrNull())` (replaces the two copy buttons and their two handlers; `copyHttpPrompt`/`copyStdioPrompt` are removed). The `rowConstraint` helper and the GridBagLayout constructor argument go away.

- [ ] **Step 2: Replace the flow layout with the grid in `cardsSection`**

Build a `JIPipeDesktopCardGrid` with `setMinCardWidth(260)` (so a typical settings pane fits two columns after the form's label column), add one card per `ai` capability, `section.add(grid, BorderLayout.CENTER)`. Delete the first-card width-equalizing loop and the `FlowLayout` panel; the empty-capabilities early return stays (no grid is added).

- [ ] **Step 3: Compile and run the neighboring tests**

Run: `mvn test -pl jipipe-core -Dtest='AISettingsPageDataTest,AcpMcpPromptGeneratorTest,JIPipeDesktopCardTest,JIPipeDesktopCardGridLayoutTest'`
Expected: PASS (no test couples to the card's internals; the AI page test pins the capability graph only).

- [ ] **Step 4: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopCapabilityCard.java jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopAISettingsStorePage.java
git commit -m "feat(#1376): capability cards on the card grid, one merged copy-instructions button"
```

---

### Task 5: Agents section onto a list-mode grid

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopAISettingsStorePage.java` (the `agentsSection` method)

**Interfaces:**
- Consumes: `JIPipeDesktopCardGrid` in `Mode.LIST`, `JIPipeDesktopCard` with subtitle headers (Tasks 2-3).
- Keeps: `JIPipeDesktopAgentListItem` untouched (the agent picker panel and its test still use it).

- [ ] **Step 1: Build the agent rows as list-mode cards**

In `agentsSection`, replace the `BoxLayout` rows panel with `JIPipeDesktopCardGrid` (`setMode(Mode.LIST)`). Each row becomes a `JIPipeDesktopCard`: `setHeader(null, name, meta)` (meta may be null; no icon - the current rows have none), no body, footer = the state chip (only for the debug agent row, as today's `showChip` argument does) + the action button (a null action renders the disabled "Unavailable" button, same rule as `JIPipeDesktopAgentListItem`). The build order stays: debug agent first, then installed, installable, unavailable (name order within groups), and the same callbacks. Delete nothing else; `JIPipeDesktopAgentListItem` stays as is.

- [ ] **Step 2: Compile and run the suite's AI-page tests**

Run: `mvn test -pl jipipe-core -Dtest='AISettingsPageDataTest,JIPipeDesktopCardGridLayoutTest'`
Expected: PASS

- [ ] **Step 3: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopAISettingsStorePage.java
git commit -m "feat(#1376): the AI store's agent list renders as list-mode cards"
```

---

### Task 6: Project overview tips onto the grid

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/JIPipeDesktopProjectOverviewUI.java` (`refreshCenterPanel`, `addToTipsPanel`, and the tip-creating helpers' parameter types)

**Interfaces:**
- Consumes: `JIPipeDesktopCardGrid` in `Mode.CARD`, `JIPipeDesktopCard` (Tasks 2-3).

- [ ] **Step 1: Replace the hardcoded tips panel with a card grid**

In `refreshCenterPanel`, create `JIPipeDesktopCardGrid tipsGrid` (`setMinCardWidth(260)`, gaps 12) instead of the `BoxLayout` panel; change the tip helpers' first parameter from `JPanel tipsPanel` to `JIPipeDesktopCardGrid tipsGrid` (`addToTipsPanel` may keep its name for a minimal diff). Rebuild the tip card inside `addToTipsPanel`: `JIPipeDesktopCard` with `setHeader(JIPipe.RESOURCES.getIcon32("status/starred.png"), title)`, `setBodyText(text)`, and the CTA components into the footer via `addFooterComponent` (they keep their existing construction, including `UIUtils.makeButtonTransparent`). Delete the per-card `setPreferredSize(300, 250)`/`setMaximumSize`, the `RoundedLineBorder` wrapper border, the horizontal `Box.createHorizontalGlue`, and the nested `JScrollPane`; when the grid has cards, `centerPanel.addWideToForm(tipsGrid)` (the page's own scroll takes over; `scrollPane.setMinimumSize` goes with the scroll pane).

- [ ] **Step 2: Compile and run the overview-related tests**

Run: `mvn compile -pl jipipe-core -q` then `mvn test -pl jipipe-core -Dtest='JIPipeDesktopCardTest,JIPipeDesktopCardGridLayoutTest'`
Expected: compile clean, tests PASS.

- [ ] **Step 3: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/JIPipeDesktopProjectOverviewUI.java
git commit -m "feat(#1376): project overview tip cards on the card grid (hardcoded 300x250 gone)"
```

---

### Task 7: Statistics cards onto the new card; the old card class dies

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/panels/JIPipeDesktopCard.java` (gains the variant accent)
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/panels/JIPipeDesktopCardVariant.java` (moved from `components.cards`, unchanged content)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/statistics/ui/JIPipeDesktopStatisticsUI.java`
- Modify (import line only): the 12 statistics item files + `JIPipeStatisticsItem.java` that reference `JIPipeDesktopCardVariant`
- Delete: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/cards/` (old card + variant) and `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/cards/JIPipeDesktopCardTest.java`

**Interfaces:**
- Consumes: `JIPipeDesktopCard` (Tasks 2-3).
- Produces: `JIPipeDesktopCard.setVariant(JIPipeDesktopCardVariant)` - tints the header block with the variant's semantic color mixed into the panel background (the old card's rule: `ColorUtils.mix(variantColor, Panel.background, 0.92)`); `Variant.Default` tints nothing. The enum keeps its name and values (Default, Primary, Secondary, Success, Warning, Danger, Info) so the statistics items' `getCardVariant()` contracts are unchanged apart from the import.
- The statistics cards keep their `JIPipeDesktopRow` responsive container (a 12-column span grid that already exists); the card GRID of this toolkit is not used here.

- [ ] **Step 1: Move the variant enum and add the variant accent to the card**

Move `JIPipeDesktopCardVariant.java` to the panels package (package line only). In `JIPipeDesktopCard`: add a `private JIPipeDesktopCardVariant variant = JIPipeDesktopCardVariant.Default;` field, `public void setVariant(JIPipeDesktopCardVariant variant)`, and apply the tint in `rebuildHeader()`/`assemble()`: when the variant resolves a color, `headerBlock.setBackground(ColorUtils.mix(variantColor, UIManager.getColor("Panel.background"), 0.92))` and `headerBlock.setOpaque(true)`, else `setOpaque(false)`. Theme colors at build time (the global constraint).

- [ ] **Step 2: Rebuild the two statistics card factories on the new card**

In `JIPipeDesktopStatisticsUI`: `createProminentCard` drops the old card - `JIPipeDesktopCard card = new JIPipeDesktopCard(); card.setHeader(JIPipe.RESOURCES.getIcon32(item.getIcon32()), item.getName()); card.setVariant(item.getCardVariant()); card.setBody(bodyPanel);` (the body panel keeps its value label + chart construction). `createInfoCard` replaces its hand-rolled `JPanel(new BorderLayout(8,0))` + `RoundedLineBorder` with the same new-card shape: header (icon, name), body = the value label panel; the variant tint replaces the plain background. The icon/title/value construction inside the bodies stays as is.

- [ ] **Step 3: Update the variant imports and delete the old package**

In the 12 statistics item files and `JIPipeStatisticsItem.java`, replace `org.hkijena.jipipe.desktop.commons.components.cards.JIPipeDesktopCardVariant` with `org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopCardVariant`. Delete the old `components/cards` package (card, variant) and its test - nothing references them after this task.

- [ ] **Step 4: Verify (refactor task: the suite is the test)**

Run: `mvn test -pl jipipe-core 2>&1 | tail -3`
Expected: BUILD SUCCESS (behavior-preserving refactor; the visual result is the user's eyeball round).

- [ ] **Step 5: Commit**

```bash
git add -A
git commit -m "feat(#1376): the statistics cards move to the new card toolkit; the old card class is deleted"
```

---

### Task 8: Whole-feature verification

**Files:** none (verification only)

- [ ] **Step 1: Run the full jipipe-core suite**

Run: `mvn test -pl jipipe-core`
Expected: BUILD SUCCESS, 0 failures (the suite was 1845 tests before this feature; the new card, grid, and prompt tests add to it).

- [ ] **Step 2: Dash rule sweep over the touched files**

Run: `git diff HEAD~6 --name-only` to list the feature's files, then `git diff HEAD~6 | grep -P "[\x{2013}\x{2014}]"` (adjust the range to the feature's first commit).
Expected: no em/en dash matches.

- [ ] **Step 3: Hand the three pages to the user for the eyeball check**

The user verifies in the running app: AI store capabilities grid (uniform cards, MCP card with one copy button, narrow pane collapsing to rows), AI store agents list, project overview tips (no 300x250 boxes, reflow on window resize). No Swing tests are written for this per the project's test policy.

- [ ] **Step 4: Commit (only if the user's eyeball round produced fixes)**

Fix rounds commit individually with `fix(#1376): ...` messages.
