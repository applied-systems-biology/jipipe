# Card toolkit design: JIPipeDesktopCardGrid and JIPipeDesktopCard

Date: 2026-11-23
Status: approved in conversation (structure, modes, auto-collapse, MCP button merge)
Work item: #1376 (general desktop infrastructure; not ACP-specific)

## Intent and why

Card-like layouts recur across JIPipe's desktop UI and are hand-rolled each time:

- The AI store page's capability grid is a `FlowLayout` where every card keeps
  its own measured height and the width hack (widest card wins) only equalizes
  widths: a card with extra actions (the MCP card's two "Copy instructions"
  buttons) renders taller and misaligned against its neighbors.
- The project overview's tip cards are hard-coded to exactly 300x250 px
  (`addToTipsPanel`), which violates the "never assume text sizes" rule and
  cannot respond to the pane width.
- The AI store's agent list is a `BoxLayout` of custom rows with no shared
  sizing machinery.

Swing has no equivalent of a responsive card grid. This design introduces one
reusable, Bootstrap-like card toolkit so such layouts are set up easily and
render uniformly.

## Goals

- `JIPipeDesktopCard`: a uniform card scaffold with an optional header (icon +
  bold title), a body (arbitrary component; convenience constructor/setter for
  description text), and an optional footer row (chips, buttons) separated by
  a top border line. Card chrome (border, padding) comes from the component,
  not from each host panel.
- `JIPipeDesktopCardGrid`: a panel with a custom `LayoutManager2` that reflows
  on resize. Options:
  - `Mode CARD` (grid of cards) or `LIST` (rows: icon + title left,
    description flexible middle, actions right). The hosting section sets the
    default mode; there is no user-facing toggle.
  - `minCardWidth` (px): the driver for auto column count in CARD mode and the
    collapse threshold.
  - `columns` (optional fixed upper bound on the column count; 0 = auto).
  - `forceVertical` (optional: CARD mode always renders one full-width column).
  - horizontal/vertical gaps.
  - optional whole-grid uniform height (all rows as tall as the tallest card).
- Auto-collapse: in CARD mode, when fewer than 2 columns fit at
  `minCardWidth` (available width < 2 * minCardWidth + gap), the grid renders
  LIST instead. A section that is too narrow for a meaningful grid degrades to
  the denser list without any developer code. LIST never upgrades back to CARD.
- Equal sizing in CARD mode: every card in a row gets the same width (the
  column width) and the same height (the tallest card in the row).
- Scroll-pane integration: correct preferred height inside a
  `JScrollPane` with `HORIZONTAL_SCROLLBAR_NEVER` (the established
  `JIPipeDesktopWrapLayout` pattern), so page-level vertical scrolling works.
- All sizes measured (FontMetrics / preferred sizes), never assumed, per the
  codebase rule.

## Non-goals

- No user-facing card/list toggle, no persistence of layout choices.
- No drag & drop, reordering, or selection machinery.
- No row virtualization (card counts are small: tens, not thousands).
- Not a general-purpose layout manager for non-card content.

## Anti-goals (would count as failure)

- Hardcoded pixel sizes that encode text dimensions.
- A component that only fits one host's needs (must serve settings pages and
  the project overview without host-specific branches).

## Constraints

- Java 21, Swing, JIPipe theme system (`ThemeUtils.getCurrentStyle()`), light
  and dark themes must both render correctly.
- Lives in jipipe-core, `org.hkijena.jipipe.desktop.commons.components.panels`
  (next to `JIPipeDesktopFormPanel`), so both the settings UI and the project
  overview can use it.

## Approaches considered

1. **Custom `LayoutManager2` inside `JIPipeDesktopCardGrid` (chosen).** The
   layout computes the column count from the parent's current width, wraps
   cards into rows, and sizes each card to (column width, row max height).
   Mode switching is the layout telling each card its effective mode; the card
   swaps between two internal layouts (column for CARD, row for LIST) while
   keeping its content components. Clean resize behavior, no state churn,
   scroll-pane compatible.
2. **GridBagLayout re-flow on `componentResize`** (rejected): re-adding
   constraints on every resize fights the scroll pane and churns layout state;
   mode switching would need re-parenting anyway.
3. **Fixed columns only** (rejected): does not survive narrow settings panes;
   it is exactly the class of bug this toolkit replaces.

## API sketch

```java
JIPipeDesktopCard card = new JIPipeDesktopCard();
card.setHeader(icon, "MCP");
card.setBodyText("MCP service exposing JIPipe operations to agents");
card.addFooterComponent(chip);
card.addFooterComponent(button);

JIPipeDesktopCardGrid grid = new JIPipeDesktopCardGrid();
grid.setMode(Mode.CARD);        // or Mode.LIST
grid.setMinCardWidth(300);      // column driver + collapse threshold
grid.setColumns(0);             // 0 = auto, > 0 = upper bound
grid.setForceVertical(false);   // true = CARD always renders one column
grid.setUniformHeight(false);   // true = all rows as tall as the tallest card
grid.setGaps(12, 12);
grid.addCard(card);
```

## Migration targets

0. **Statistics cards** (added in-session, 2026-11-23): the statistics
   plugin's cards move onto the new card so the old
   `components.cards.JIPipeDesktopCard` can be deleted and the toolkit card
   reclaims the plain name. The new card gains the variant accent (a semantic
   header tint, the old card's `JIPipeDesktopCardVariant` enum moves to the
   panels package). The statistics cards keep their existing
   `JIPipeDesktopRow` responsive container (an existing 12-column span grid;
   not the new card grid).

1. **AI store page, capabilities section**
   (`JIPipeDesktopAISettingsStorePage.cardsSection`): the FlowLayout + width
   hack is replaced by a `JIPipeDesktopCardGrid` (Mode.CARD, minCardWidth
   ~300). `JIPipeDesktopCapabilityCard` is rebuilt on `JIPipeDesktopCard`:
   header = capability icon + name, body = description, footer = status chip +
   action button(s).
2. **MCP copy buttons merge**: the two buttons ("Copy instructions for agent",
   "Copy stdio fallback instructions") become one **"Copy instructions for
   agent"**. `AcpMcpPromptGenerator` gains a combined generator that presents
   both connection options in one prompt (streamable HTTP preferred, stdio
   proxy fallback after it), explicitly telling the agent to pick whichever
   transport its client supports. The existing `http()`/`stdio()` generators
   stay (tests pin them; they remain meaningful single-transport variants).
3. **AI store page, agents section**
   (`JIPipeDesktopAISettingsStorePage.agentsSection`): the BoxLayout rows
   become a `JIPipeDesktopCardGrid` in Mode.LIST. The agent rows keep their
   content and ordering semantics (built-in debug agent first, then installed,
   installable, unavailable; name order within groups).
4. **Project overview tips** (`JIPipeDesktopProjectOverviewUI.addToTipsPanel`
   and its callers): the hardcoded 300x250 panels become `JIPipeDesktopCard`s
   in a Mode.CARD grid (minCardWidth ~300). The star icon + bold title moves
   to the card header, the description text into the body, the CTA buttons
   into the footer (which already has the top separator look). The tips grid
   joins the page as a wide form row as the tips panel does today.

## Behavior details

- Column count in CARD mode:
  `cols = forceVertical ? 1 : max(1, min(columnsUpperBound, (width + hgap) / (minCardWidth + hgap)))`.
  If `cols < 2` and not forceVertical: render LIST (auto-collapse).
- LIST rows: header block (icon + title) west, body east of it with flexible
  width (wrapping text measures its height at the available width), footer
  components right-aligned. One row per card; the row height is the tallest
  component's height.
- Card content components are shared between both internal layouts: switching
  mode re-parents them, it does not rebuild them (actions stay wired).
- The grid's preferred size inside a scroll pane is computed against the
  viewport's width when the parent is a `JViewport` (WrapLayout pattern);
  otherwise at full column count.

## Builder-check resolutions (2026-11-23)

The builder check raised eleven questions; their resolutions (all settled
from the conversation or as builder calls, none required a new user
decision):

1. **Text wider than the column**: the card body is height-for-width
   measured (the card's layout measures the body at the column width). The
   toolkit ships a wrapping text body (`setBodyText`, a read-only word-wrapped
   text area); the capability descriptions and tip texts use it. This also
   fixes the current single-line `JLabel` descriptions clipping at narrow
   widths.
2. **Collapse width source**: the grid lays out and measures against its own
   width (whatever its parent gives it after a form row's label column). The
   threshold stays `columns < 2`; hosts tune `minCardWidth` so a normal pane
   keeps its grid (the capabilities section uses ~260, not 300, so a typical
   settings pane fits two columns).
3. **List rows without a body**: the header supports an optional subtitle
   line (the agent row's version/meta). An empty body keeps the flexible
   middle spacer, so actions stay right-aligned on every row.
4. **Tips wrapper elements**: the tips' nested scroll pane, minimum size, and
   outer border are removed with the hardcoded panels; the tips grid becomes
   one wide form row inside the page's existing scroll (single vertical
   scroll), card chrome comes only from the cards.
5. **Live updates**: no update machinery in the toolkit. Hosts rebuild the
   grid on state changes exactly as they rebuild their pages today (the
   store page already re-queries the registry on every build).
6. **Agent picker stays**: `JIPipeDesktopAgentListItem` is kept for
   `JIPipeDesktopAgentPickerPanel` (a modal chooser whose rows are buttons,
   plus its test). Only the store page's agents section migrates to the
   toolkit. The old class is not deleted.
7. **Header icons**: the header takes any `Icon`; hosts pass what they use
   today (32 px for capability cards and tips).
8. **Combined MCP prompt**: `AcpMcpPromptGenerator.combined(String url,
   List<String> command, String token, String tokenFilePath)` - the HTTP
   option first (bearer token spelled out when present, omitted otherwise),
   the stdio proxy fallback second (token file path named when present), and
   an explicit "choose whichever transport your client supports" sentence.
   The test pins: both options present, token rules matching the existing
   generators.
9. **Preferred size outside a viewport**: computed as a single row of cards
   at their preferred sizes (FlowLayout parity; both real hosts sit in scroll
   panes, so this path is a fallback only).
10. **LIST mode column count**: always one row per card; `columns`,
    `forceVertical`, and `minCardWidth`'s column role are CARD-mode only
    (`minCardWidth` keeps no meaning in LIST mode).
11. **Test coupling**: no existing test builds the capability card, the tips
    panel, or asserts the store page's layout; the MCP prompt tests stay and
    gain the combined-prompt case. The layout math gets new headless tests.

## Testing

Per the project's test policy:

- The layout math (column count at a given width, collapse threshold, row
  packing) is non-trivial logic and gets headless unit tests.
- The combined MCP prompt gets a unit test (contains both options; token
  handling matches the existing generators' rules).
- No Swing interaction/structure tests: the user verifies the rendering by
  eye in the running app.

## What is left to the builder

- Exact paddings, arc radii, and border colors (match the existing cards:
  `RoundedLineBorder` look of the tips, the flat line border of the capability
  cards - unify on one look).
- The precise API shape for the header overload(s).
- Theme integration details (chip colors stay the responsibility of the chips
  themselves; the card only reserves the footer slot).
