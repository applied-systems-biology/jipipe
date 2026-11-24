# Agent Icons + Settings Agent Search Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Show registry icons for agents in the AI panel's agent picker and the AI settings store page (pre-resized 16/24/32/64, cached on disk), and add a search field to the settings page's agent list.

**Architecture:** One new headless service (`AcpAgentIconCache`) that fetches a catalog entry's `iconUrl` on a background executor, resizes it at fetch time into the four standard JIPipe icon sizes, stores one PNG per size under the user dir, and serves `getIcon16/24/32/64(agentId)` lookups that mirror `JIPipeResourceManager`'s interface (ready `ImageIcon`, no Swing scaling at use time, built-in fallback icon when absent). The two list UIs pass the loaded icons into their existing icon slots; the settings agents section gains a picker-style live search.

**Tech Stack:** Java 21 Swing, java.net.http.HttpClient (mirroring `AcpAgentCatalog`'s fetch), Java2D scaling, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-11-24-agent-icons-and-settings-search-design.md`

## Global Constraints

- No em dashes or en dashes anywhere (plain hyphens).
- Registered IDs and icon names are stable string literals; the fallback icon name is `actions/ai-chat.png`.
- Network fetches and file writes never run on the EDT; EDT callbacks go through `SwingUtilities.invokeLater`.
- The icon cache is best-effort: any failure is silent (no error UI, no exception past `ensureCached`); lists must never break over a missing icon.
- Headless tests only (no Swing interaction tests; the user verifies visuals by eye). Tests cover non-trivial logic: scaling, cache layout, invalidation, fallback, callbacks.
- Full-suite baseline: `mvn test -pl jipipe-core` green (1970 tests, 0 failures, 2 pre-existing skips).
- GOTCHA: stale compiled classes cause phantom NoSuchMethodError; delete the affected `jipipe-core/target/classes|test-classes` subpackage and rerun when it appears.

## Review Focus

- Non-square registry icons (wide/tall logos) must fit the square canvas without distortion: aspect-preserving fit, centered, transparent padding. Pinned by `storeScaledWritesAllStandardSizes` (Task 1).
- Icon fetch failure (offline, 404, unsupported scheme) must leave the row usable with the fallback icon, silently. Pinned by `failedFetchFallsBackSilently` (Task 1).
- A catalog refresh that changes an entry's `iconUrl` must stale the old cached icons and re-fetch. Pinned by `changedIconUrlStalesTheCache` (Task 1).
- Rows built while an icon is still downloading must repaint when the icon lands (EDT callback after a successful store). Pinned by `storeInvokesCallbackOnEdt` (Task 1), wired in Tasks 2 and 3.
- Blank or whitespace-only search queries must show every row (both lists). Pinned by `matchesSearchQueryIgnoresBlankQueries` (Task 3).

---

### Task 1: `AcpAgentIconCache` (fetch, pre-resize, cache, lookup)

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentIconCache.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentRuntime.java` (add lazy `getIconCache()`)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentIconCacheTest.java`

**Interfaces:**
- Consumes: `AcpAgentCatalogEntry` (record with `id()`, `iconUrl()`, both nullable `iconUrl`), `JIPipe.RESOURCES.getIcon16/24/32/64(String)` (ImageIcon getters on `JIPipeResourceManager`), `AcpAgentCatalog.DEFAULT_TIMEOUT` (reuse as the HTTP timeout).
- Produces (Tasks 2-3 rely on these exactly):
  - `public AcpAgentIconCache(Path userDir, Executor backgroundExecutor)` - icons live under `userDir.resolve("ai/acp-icons")`
  - `public static final int[] SIZES = {16, 24, 32, 64}`
  - `public void ensureCached(AcpAgentCatalogEntry entry, Runnable onLoaded)` - enqueues a background fetch+store when the cache is not fresh; `onLoaded` runs on the EDT (via `invokeLater`) ONLY after a successful store; never throws
  - `public ImageIcon getIcon16(String agentId)` / `getIcon24` / `getIcon32` / `getIcon64` - cached PNG of that size, else the built-in fallback at that size (`actions/ai-chat.png`); never null, never throws
  - `public AcpAgentRuntime#getIconCache()` - lazy singleton on the runtime (wires `backgroundExecutor` to `getExecutor()`, wrapping the `Runnable` in a `JIPipeRunnable` the way `JIPipeDesktopAgentPickerPanel.refreshFromNetwork` does, task label "Fetching agent icon")

**Design decisions (binding):**
- Cache layout: `ai/acp-icons/<agentId>/16.png|24.png|32.png|64.png` plus `source.txt` containing the fetched `iconUrl`.
- Freshness (`isFresh`): the agent dir contains `source.txt` whose content equals the entry's current `iconUrl` AND all four size PNGs exist. Otherwise stale.
- `ensureCached` with a null/blank `iconUrl` deletes the agent's cache dir (the lookup then falls back) and never fetches.
- Scaling at fetch time: decode the downloaded image, for each size paint it aspect-preserving (fit, centered, transparent padding) onto an S x S `BufferedImage.TYPE_INT_ARGB` with bilinear interpolation, write PNG. Atomic per file (temp file + `ATOMIC_MOVE`) so an EDT read never sees a torn PNG.
- In-memory memoization: `ConcurrentHashMap<String, ImageIcon>` keyed `"<agentId>@<size>"` caching SUCCESSFUL file reads only; a fallback (miss) is never memoized, and a successful store invalidates the agent's memo entries - so a row that fell back picks the icon up on its next lookup after arrival.
- HTTP fetch mirrors `AcpAgentCatalog` (`HttpClient`, `followRedirects(NORMAL)`, connect+request timeout `AcpAgentCatalog.DEFAULT_TIMEOUT`); `iconUrl` is parsed as URI; any exception anywhere in the fetch/store path is caught and swallowed.
- The runtime wrapper gives the background task a fresh UUID and `JIPipeProgressInfo` (same shape as the picker's fetch runnable).

- [ ] **Step 1: Write the failing tests** in `AcpAgentIconCacheTest` (headless, JUnit 5; construct the cache with `new AcpAgentIconCache(tempDir, Runnable::run)` - a same-thread executor makes fetches deterministic):
  - `storeScaledWritesAllStandardSizes`: store a 100x40 source (non-square, via the package-private seam `storeScaledAndNotify(agentId, iconUrl, source)`); assert `16.png|24.png|32.png|64.png` exist under `ai/acp-icons/<id>/`, each decodes to exactly S x S, and the 64 px decode has non-transparent pixels only within a 64x40-or-smaller centered band (aspect preserved, no stretch).
  - `getIconReturnsCachedImageWithoutSwingScaling`: after `storeScaledAndNotify`, `getIcon64(id).getIconWidth() == 64` (and 16/24/32 likewise).
  - `unknownAgentFallsBackToBuiltinIcon`: for an id never stored, all four getters return non-null icons matching the built-in fallback sizes (16/24/32/64).
  - `failedFetchFallsBackSilently`: `ensureCached` with an entry whose `iconUrl` is `file:///nonexistent/x.png` (unsupported scheme) must not throw, must leave no size PNGs, and `getIcon16(id)` still falls back.
  - `changedIconUrlStalesTheCache`: store for URL A (`isFresh` true), then `ensureCached` with URL B and a recording executor; assert the executor received exactly one task and `isFresh` is false until the store runs.
  - `freshCacheIsNotRefetched`: after a store for URL A, `ensureCached` with URL A enqueues nothing (recording executor stays empty).
  - `storeInvokesCallbackOnEdt`: the store-and-notify path lives in a package-private seam `storeScaledAndNotify(String agentId, String iconUrl, BufferedImage source)` (does the store, invalidates memo entries, then invokes `onLoaded`-style callbacks on the EDT); `ensureCached` calls it after its fetch. The test calls the seam directly with a `CountDownLatch`, passing a callback that asserts `SwingUtilities.isEventDispatchThread()` and counts down; assert the latch opens within 5 seconds.
  - `blankIconUrlClearsTheCache`: store for URL A, then `ensureCached` with an entry whose `iconUrl` is null; assert the agent's cache dir no longer exists.
  - `matchesSearchQueryIgnoresBlankQueries` belongs to Task 3, not here.
- [ ] **Step 2: Run to verify RED** - `mvn test -pl jipipe-core -Dtest='AcpAgentIconCacheTest'` fails to compile (`AcpAgentIconCache` absent).
- [ ] **Step 3: Implement `AcpAgentIconCache`** per the design decisions above; expose `storeScaledAndNotify(String agentId, String iconUrl, BufferedImage source)` and `boolean isFresh(String agentId, String iconUrl)` as package-private seams for the tests. Add `getIconCache()` to `AcpAgentRuntime` (lazy field, `synchronized` accessor or double-checked; construct with `getUserDir()` and an adapter wrapping `getExecutor()`).
- [ ] **Step 4: Run to verify GREEN** - same command, 8/8 pass.
- [ ] **Step 5: Commit** - `git add` the three files; `feat(#1376): agent icon cache with pre-resized standard sizes`

### Task 2: Icons in the picker and the settings agent rows (+ picker row stretch fix)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopAgentListItem.java` (add `setIcon(Icon)` + vertical no-stretch cap)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAgentPickerPanel.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopAISettingsStorePage.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopAgentListItemTest.java`

**Interfaces:**
- Consumes: `AcpAgentIconCache` exactly as produced by Task 1; `AcpDebugAgent.LAUNCH_CONFIG_ID` (the debug agent's pseudo agent id for lookups - it is never cached, so lookups always fall back).
- Produces: `JIPipeDesktopAgentListItem.setIcon(Icon icon)` - sets the icon left of the bold name label (`name.setIcon(icon)`; null clears). No constructor change. Also `getMaximumSize()` returns `(Integer.MAX_VALUE, getPreferredSize().height)` - the rows sit in BoxLayout Y_AXIS columns (the picker), which stretches components vertically to fill the container; the cap keeps each row at its measured height and the extra space below the last row.

**Design decisions (binding):**
- Picker (`rowComponent`): after building the item, set the 16 px icon - `item.setIcon(cache.getIcon16(row.debugAgent() ? AcpDebugAgent.LAUNCH_CONFIG_ID : row.entry().id()))`. The cache reference comes from `runtime.getIconCache()`.
- Picker (`renderRows`): for each catalog entry rendered, call `cache.ensureCached(entry, this::renderRows)` (the EDT callback re-renders; rows built before arrival repaint then). Guard: `renderRows` is already EDT-only.
- Settings (`agentsSection`): the page keeps a `Map<String, JIPipeDesktopCard> cardsByAgentId` for the catalog rows it built; `agentRow` gains an `Icon icon` parameter passed into `card.setHeader(icon, name, meta)`; the debug agent row uses `cache.getIcon24(AcpDebugAgent.LAUNCH_CONFIG_ID)`, catalog rows `cache.getIcon24(entry.id())` at 24 px. For each catalog row, call `cache.ensureCached(entry, callback)` where the callback (already EDT-invoked by the cache) re-sets that card's header with the fresh `getIcon24` and calls `card.revalidate(); card.repaint();` - only when the card is still displayed (`cardsByAgentId` holds it). Do NOT wrap the callback body in another `invokeLater` (controller ruling: the cache already invokes on the EDT).
- One headless test for the stretch cap (it is measurable geometry, not UI structure): `listItemDoesNotStretchVertically` in the new `JIPipeDesktopAgentListItemTest` - construct a `JIPipeDesktopAgentListItem`, assert `getMaximumSize().height == getPreferredSize().height` and `getMaximumSize().width == Integer.MAX_VALUE`.
- The icons-in-lists wiring itself stays eyeball-round (no Swing interaction tests).

- [ ] **Step 1: Implement** the three modifications above (small, mechanical).
- [ ] **Step 2: Verify** - `mvn test -pl jipipe-core -Dtest='AcpAgentIconCacheTest'` still green, then `mvn compile -pl jipipe-core -q` clean.
- [ ] **Step 3: Commit** - `feat(#1376): agent icons in the picker and the settings agent list`

### Task 3: Settings agents search

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentCatalogEntry.java` (add `matchesSearchQuery`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopAISettingsStorePage.java` (search field)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAgentPickerPanel.java` (delegate `matchesFilter`)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentCatalogEntryTest.java`

**Interfaces:**
- Consumes: `AcpAgentCatalogEntry` record; the picker's existing search-field construction pattern (`JTextField` + `putClientProperty("JTextField.placeholderText", ...)`, document listener rebuilding the rows).
- Produces: `public boolean matchesSearchQuery(String query)` on `AcpAgentCatalogEntry` - blank query matches everything; otherwise case-insensitive match on name (falling back to id when name is null) or id.

**Design decisions (binding):**
- `JIPipeDesktopAgentPickerPanel.matchesFilter(entry, query)` becomes a one-line delegate to `entry.matchesSearchQuery(query)` (its public API and semantics unchanged).
- The settings agents section builds a `JToolBar` (floatable false) between the section header and the rows grid: search field (placeholder "Search agents") with the picker's document-listener pattern; every keystroke re-filters.
- Filtering: rebuild the grid contents on each keystroke - the debug agent row is shown when the query is blank or matches `AcpDebugAgent.AGENT_NAME` case-insensitively; each catalog row is shown when `entry.matchesSearchQuery(query)` holds. When the query is non-blank and NO row matches, show a single disabled-foreground label "No agent matches '<query>'" in place of the grid.
- Test names kept exactly: `matchesSearchQueryIgnoresBlankQueries` (blank and whitespace-only queries match any entry), `matchesSearchQueryMatchesNameAndId` (case-insensitive name match; id match when name is null).

- [ ] **Step 1: Write the failing tests** in `AcpAgentCatalogEntryTest` (plain JUnit, no Swing): the two names above, constructing entries with name/id variants.
- [ ] **Step 2: Run to verify RED** - `mvn test -pl jipipe-core -Dtest='AcpAgentCatalogEntryTest'` fails to compile (`matchesSearchQuery` absent).
- [ ] **Step 3: Implement** `matchesSearchQuery` on the record + the picker delegate + the settings search field per the decisions above.
- [ ] **Step 4: Run to verify GREEN** - both test classes green.
- [ ] **Step 5: Full suite** - `mvn test -pl jipipe-core` green (baseline 1970 + 2 new = 1972, 0 failures, 2 pre-existing skips).
- [ ] **Step 6: Commit** - `feat(#1376): search field for the settings agent list`
