# Cache Indicator View Modes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Output slot cache indicators gain three view modes (Icon / Compact count / Exact count, compact as new default) selectable via a new UI-category application setting, and the slot-state colors move from hardcoded constants into the theme system.

**Architecture:** A new enum `JIPipeCacheIndicatorViewMode` carries the three modes plus the pure compact-count abbreviation. `JIPipeGraphEditorUIApplicationSettings` (UI category, existing "Graph editor" sheet) stores the mode; `StandardParametersPlugin` registers the enum as a parameter type. `JIPipeDesktopGraphNodeUI` reads the mode at layout (`updateSize`) and paint (`paintSlot`) time, stores per-slot cached row counts in the slot active area, and draws a right-aligned badge whose zone reservation follows the sizing contract. Three slot-state colors become `JIPipeDesktopModernThemeStyle` fields.

**Tech Stack:** Java 21, Swing (custom painting), Jackson-annotated theme style JSON, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-12-03-cache-indicator-view-modes-design.md` (work item [1429](https://asb-git.hki-jena.de/RGerst/jipipe/-/work_items/1429) + session clarifications)

## Global Constraints

- Java 21, Maven multi-module; all changes live in `jipipe-core`.
- No em dashes or en dashes anywhere (code, Javadoc, comments, user-facing strings). Plain hyphens only.
- Registration IDs are stable string literals, never code-derived: the enum parameter type id is exactly `"jipipe:ui:cache-indicator-view-mode"` (persisted in settings).
- Never assume text sizes: badge and zone widths are measured from `FontMetrics` of the same font source at layout and paint time (review ruling 20: drawing, hit areas, and `updateSize` must never drift; one native measurement times zoom).
- Test policy: no Swing UI structure tests, no AWT-machinery tests, no tests for trivial getters. Only the pure functions (compact format, zone sizing) and the ship-set/style contracts get tests. Verify test runs by exit code / surefire summary, never by grepping quiet output.
- Registry tests assert presence, not exact counts (plugins may register more parameter types).
- The setting lives in the existing `JIPipeGraphEditorUIApplicationSettings` sheet (UI category) so it renders automatically; no manual settings form code.
- Behavior-preserving theming: every bundled style JSON ships the current hardcoded values; dark-theme retuning is out of scope (deferred minor, see ledger).
- Branch: `1429-cache-indicator-view-modes` off `master`.

## Review Focus

1. **Locale decimal comma:** `formatCompactCount` must emit `1.3K`, never `1,3K` (German locale is the primary user base). No `String.format` without `Locale.ROOT`; the implementation uses integer tenths math. Pinned by Task 2's format test.
2. **Zoom drift:** the badge drawn width must be the same native measurement that `updateSize` reserved, times zoom. Pinned by the zone test (Task 4) and the manual zoom check (Task 5).
3. **Headless off-view measurement:** `NodeFootprintCache` instantiates node UIs headless (`getGraphics()` null, graph without project, so counts are null). The compact zone widens footprints; each operation builds a fresh `NodeFootprintCache` that reads the live setting, so nothing stale is cached. Pinned by running `QueryGraphFootprintTest` in Task 5.
4. **Cache event storms:** the cache-modified debouncer now also re-layouts (size=true) because exact mode must resize when counts change; in icon/compact modes the recomputed widths are identical so there is no visual churn. Verified by eye during a run (Task 5).
5. **Uncached vs 0 rows:** an uncached output shows no badge in every mode; a cached 0-row output shows the grey `0` badge (count modes only) and no green bar. Pinned partially by the format test's 0 case; visually verified in Task 5.

---

### Task 1: Theme colors for the three slot states

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/theme/JIPipeDesktopModernThemeStyle.java`
- Modify: `jipipe-core/src/main/resources/org/hkijena/jipipe/styles/JIPipe Classic Light.json`
- Modify: `jipipe-core/src/main/resources/org/hkijena/jipipe/styles/JIPipe Dark.json`
- Modify: `jipipe-core/src/main/resources/org/hkijena/jipipe/styles/JIPipe Dark Neon.json`
- Modify: `jipipe-core/src/main/resources/org/hkijena/jipipe/styles/JIPipe Dark High Contrast.json`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/commons/nodeui/JIPipeDesktopGraphNodeUI.java` (lines 78-79, 838, 1021, 1113-1114)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/theme/ThemeStyleSlotColorsTest.java` (create)

**Interfaces:**
- Produces: `JIPipeDesktopModernThemeStyle.getNodeSlotCached()`, `getNodeSlotDisconnected()`, `getNodeSlotCacheEmpty()` (all `Color`, JSON keys `node-slot-cached`, `node-slot-disconnected`, `node-slot-cache-empty`). Later tasks read these at paint time.

- [ ] **Step 1: Write the failing style ship-set test**

```java
package org.hkijena.jipipe.desktop.commons.theme;

import com.fasterxml.jackson.databind.JsonNode;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.junit.jupiter.api.Test;

import java.net.URL;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Work item 1429 housekeeping: the slot state colors (disconnected, cached,
 * cached with 0 rows) moved into the theme style. Every bundled style must
 * carry all three keys: a missing key silently falls back to the class
 * default (the light value), which would render wrong on dark themes. The
 * built-in "JIPipe Light" style is the class default and has no file.
 */
public class ThemeStyleSlotColorsTest {

    private static final String[] BUNDLED_STYLE_IDS = {
            "JIPipe Classic Light", "JIPipe Dark", "JIPipe Dark Neon", "JIPipe Dark High Contrast"
    };
    private static final String[] COLOR_KEYS = {
            "node-slot-cached", "node-slot-disconnected", "node-slot-cache-empty"
    };

    @Test
    void bundledStylesCarryTheSlotStateColors() throws Exception {
        for (String styleId : BUNDLED_STYLE_IDS) {
            URL resource = ThemeUtils.class.getResource(
                    "/org/hkijena/jipipe/styles/" + styleId + ".json");
            assertNotNull(resource, "bundled style '" + styleId + "' is missing");
            JsonNode node = JsonUtils.getObjectMapper().readTree(resource);
            for (String key : COLOR_KEYS) {
                assertTrue(node.has(key),
                        "bundled style '" + styleId + "' must define '" + key + "'");
            }
        }
    }

    @Test
    void styleDeserializationCarriesTheColors() {
        for (String styleId : BUNDLED_STYLE_IDS) {
            JIPipeDesktopModernThemeStyle style = ThemeUtils.getStyleFromId(styleId);
            assertNotNull(style, "bundled style '" + styleId + "' could not be read");
            assertNotNull(style.getNodeSlotCached(), styleId + " node-slot-cached");
            assertNotNull(style.getNodeSlotDisconnected(), styleId + " node-slot-disconnected");
            assertNotNull(style.getNodeSlotCacheEmpty(), styleId + " node-slot-cache-empty");
        }
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn test -Dtest=ThemeStyleSlotColorsTest -pl jipipe-core`
Expected: FAIL (compile error: the three getters do not exist).

- [ ] **Step 3: Add the color fields to `JIPipeDesktopModernThemeStyle`**

In the "Graph/Nodes" section, directly after the `nodeSlotBackground` field (line 197):

```java
    @JsonProperty("node-slot-cached")
    private Color nodeSlotCached = new Color(0x95c2a8);

    @JsonProperty("node-slot-disconnected")
    private Color nodeSlotDisconnected = new Color(0xc36262);

    @JsonProperty("node-slot-cache-empty")
    private Color nodeSlotCacheEmpty = new Color(0xC8C8C8);
```

Extend the copy constructor after `this.nodeSlotBackground = other.nodeSlotBackground;` (line 302):

```java
        this.nodeSlotCached = other.nodeSlotCached;
        this.nodeSlotDisconnected = other.nodeSlotDisconnected;
        this.nodeSlotCacheEmpty = other.nodeSlotCacheEmpty;
```

Add getters/setters next to `getNodeSlotBackground()` (line 754), following the existing accessor style.

- [ ] **Step 4: Add the keys to the four bundled style JSONs**

Insert after the `"node-slot-background"` line in each of the four files (values are the current hardcoded ones, behavior-preserving on every theme):

```json
  "node-slot-cached": "#95C2A8",
  "node-slot-disconnected": "#C36262",
  "node-slot-cache-empty": "#C8C8C8",
```

Mind the JSON commas of the surrounding lines.

- [ ] **Step 5: Replace the constant usages and delete the constants**

In `JIPipeDesktopGraphNodeUI.java`:
- Delete `COLOR_SLOT_CACHED` and `COLOR_SLOT_DISCONNECTED` (lines 78-79). A repo-wide grep shows no other users.
- Line 838 (whole-node outline for run-set cached nodes): `g2.setColor(ThemeUtils.getCurrentStyle().getNodeSlotCached());`
- Line 1021 (`paintOutputSlots` indicator color argument): `ThemeUtils.getCurrentStyle().getNodeSlotCached()` in place of `COLOR_SLOT_CACHED`.
- Lines 1113-1114 (`paintInputSlots`): `ThemeUtils.getCurrentStyle().getNodeSlotDisconnected()` in place of both `COLOR_SLOT_DISCONNECTED` occurrences.

(Reading the style at paint time is the established pattern, e.g. `isFrameworkBadgeEnabled`; it picks up theme changes on the next repaint without new plumbing.)

- [ ] **Step 6: Run the test to verify it passes**

Run: `mvn test -Dtest=ThemeStyleSlotColorsTest -pl jipipe-core`
Expected: PASS (check the exit code / surefire summary).

- [ ] **Step 7: Commit**

```bash
git add -A
git commit -m "refactor(#1429): move slot state colors into the theme style"
```

---

### Task 2: View mode enum with the compact count formatter

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/commons/nodeui/JIPipeCacheIndicatorViewMode.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/grapheditor/commons/nodeui/JIPipeCacheIndicatorViewModeTest.java` (create)

**Interfaces:**
- Produces: `enum JIPipeCacheIndicatorViewMode { Icon, CompactCount, ExactCount }` and `public static String JIPipeCacheIndicatorViewMode.formatCompactCount(int count)`. Tasks 3 and 4 consume both.

- [ ] **Step 1: Write the failing format test**

Create the test class with the enum's package; the other tests of this plan append to the same class:

```java
package org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the pure logic of the cache indicator view modes (work item 1429):
 * the compact count abbreviation. No Swing interaction.
 * <p>
 * Format contract: counts below 1000 are exact; larger counts use the K/M/B/T
 * scale with one decimal below 10 and a floored integer otherwise, so the
 * label never exceeds 4 characters. Floor (not round) keeps the bound: 999999
 * renders as "999K", 1000000 as "1M". Integer tenths math avoids locale
 * decimal commas (the primary user base runs a German locale).
 */
class JIPipeCacheIndicatorViewModeTest {

    @Test
    void compactCountFormatsAbbreviated() {
        assertEquals("0", JIPipeCacheIndicatorViewMode.formatCompactCount(0));
        assertEquals("921", JIPipeCacheIndicatorViewMode.formatCompactCount(921));
        assertEquals("999", JIPipeCacheIndicatorViewMode.formatCompactCount(999));
        assertEquals("1K", JIPipeCacheIndicatorViewMode.formatCompactCount(1000));
        assertEquals("1.3K", JIPipeCacheIndicatorViewMode.formatCompactCount(1300));
        assertEquals("10K", JIPipeCacheIndicatorViewMode.formatCompactCount(10500));
        assertEquals("99K", JIPipeCacheIndicatorViewMode.formatCompactCount(99999));
        assertEquals("999K", JIPipeCacheIndicatorViewMode.formatCompactCount(999999));
        assertEquals("1M", JIPipeCacheIndicatorViewMode.formatCompactCount(1000000));
        assertEquals("2.5M", JIPipeCacheIndicatorViewMode.formatCompactCount(2500000));
        assertEquals("999M", JIPipeCacheIndicatorViewMode.formatCompactCount(999999999));
        assertEquals("1B", JIPipeCacheIndicatorViewMode.formatCompactCount(1000000000));
        assertEquals("2.1B", JIPipeCacheIndicatorViewMode.formatCompactCount(Integer.MAX_VALUE));
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn test -Dtest=JIPipeCacheIndicatorViewModeTest -pl jipipe-core`
Expected: FAIL (compile error: the enum does not exist).

- [ ] **Step 3: Implement the enum**

```java
package org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui;

/**
 * How the cache state of an output slot is displayed (work item 1429).
 * Selected by the "cache-indicator-view-mode" application setting.
 */
public enum JIPipeCacheIndicatorViewMode {
    /**
     * The legacy display: a database icon when the cache is present.
     */
    Icon,
    /**
     * A pre-sized badge with an abbreviated count (e.g. 1.3K). Nodes always
     * reserve the badge space, so they never resize based on the count.
     */
    CompactCount,
    /**
     * A badge with the exact count. Nodes may resize to fit the badge.
     */
    ExactCount;

    /**
     * Abbreviates an item count for the compact badge: exact below 1000,
     * then the K/M/B/T scale with one decimal below 10 and a floored integer
     * otherwise. The result never exceeds 4 characters.
     *
     * @param count the item count (non-negative)
     * @return the abbreviated label, e.g. "0", "921", "1.3K", "999M"
     */
    public static String formatCompactCount(int count) {
        if (count < 1000) {
            return Integer.toString(Math.max(count, 0));
        }
        String[] suffixes = {"K", "M", "B", "T"};
        double value = count;
        for (int i = 0; i < suffixes.length; i++) {
            value /= 1000.0;
            if (value >= 1000.0 && i < suffixes.length - 1) {
                continue;
            }
            if (value < 10.0) {
                int tenths = (int) Math.round(value * 10.0);
                if (tenths % 10 == 0) {
                    return (tenths / 10) + suffixes[i];
                }
                return (tenths / 10) + "." + (tenths % 10) + suffixes[i];
            }
            return ((int) value) + suffixes[i];
        }
        throw new IllegalStateException("unreachable");
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `mvn test -Dtest=JIPipeCacheIndicatorViewModeTest -pl jipipe-core`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/commons/nodeui/JIPipeCacheIndicatorViewMode.java jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/grapheditor/commons/nodeui/JIPipeCacheIndicatorViewModeTest.java
git commit -m "feat(#1429): cache indicator view mode enum with compact count format"
```

---

### Task 3: Application setting and enum parameter type registration

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/settings/application/JIPipeGraphEditorUIApplicationSettings.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/parameters/StandardParametersPlugin.java` (register block around line 549)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/grapheditor/commons/nodeui/JIPipeCacheIndicatorViewModeTest.java` (append)

**Interfaces:**
- Consumes: `JIPipeCacheIndicatorViewMode` (Task 2).
- Produces: `JIPipeGraphEditorUIApplicationSettings.getInstance().getCacheIndicatorViewMode()` returning `JIPipeCacheIndicatorViewMode` (default `CompactCount`); parameter key `"cache-indicator-view-mode"`; registered parameter type id `"jipipe:ui:cache-indicator-view-mode"`. Task 4 consumes the getter.

- [ ] **Step 1: Append the failing registration and default tests**

Add to `JIPipeCacheIndicatorViewModeTest` (with imports `org.hkijena.jipipe.JIPipe`, `org.hkijena.jipipe.api.parameters.JIPipeParameterTypeInfo`, `org.hkijena.jipipe.plugins.settings.application.JIPipeGraphEditorUIApplicationSettings`, `org.junit.jupiter.api.BeforeAll`):

```java
    @BeforeAll
    static void boot() {
        JIPipe.ensureInstance();
    }

    /**
     * Presence, not exact counts: plugins may register more parameter types.
     */
    @Test
    void viewModeIsRegisteredAsParameterType() {
        JIPipeParameterTypeInfo info = JIPipe.getParameterTypes()
                .getInfoById("jipipe:ui:cache-indicator-view-mode");
        assertNotNull(info, "the cache indicator view mode parameter type is not registered");
        assertEquals(JIPipeCacheIndicatorViewMode.class, info.getFieldClass(),
                "the parameter type is bound to the wrong field class");
    }

    @Test
    void settingsDefaultIsCompactCount() {
        assertEquals(JIPipeCacheIndicatorViewMode.CompactCount,
                JIPipeGraphEditorUIApplicationSettings.getInstance().getCacheIndicatorViewMode(),
                "compact count is the new default mode");
    }
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn test -Dtest=JIPipeCacheIndicatorViewModeTest -pl jipipe-core`
Expected: FAIL (compile error: `getCacheIndicatorViewMode()` does not exist).

- [ ] **Step 3: Add the setting to `JIPipeGraphEditorUIApplicationSettings`**

Add the import `org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.JIPipeCacheIndicatorViewMode`, the field next to `autoLayout` (line 34):

```java
    private JIPipeCacheIndicatorViewMode cacheIndicatorViewMode = JIPipeCacheIndicatorViewMode.CompactCount;
```

and the accessors next to the auto-layout ones (after line 225), following the sheet's pattern:

```java
    @SetJIPipeDocumentation(name = "Cache indicator",
            description = "Determines how the cache state of output slots is displayed. " +
                    "'Icon' shows a cache icon when data is cached. " +
                    "'CompactCount' shows a fixed size badge with an abbreviated item count (e.g. 1.3K); " +
                    "nodes always reserve space for the badge. " +
                    "'ExactCount' shows a badge with the exact item count; nodes may resize to fit it.")
    @JIPipeParameter("cache-indicator-view-mode")
    public JIPipeCacheIndicatorViewMode getCacheIndicatorViewMode() {
        return cacheIndicatorViewMode;
    }

    @JIPipeParameter("cache-indicator-view-mode")
    public void setCacheIndicatorViewMode(JIPipeCacheIndicatorViewMode cacheIndicatorViewMode) {
        this.cacheIndicatorViewMode = cacheIndicatorViewMode;
    }
```

- [ ] **Step 4: Register the enum parameter type**

In `StandardParametersPlugin.register()`, directly after the `jipipe:ui:graph-editor-auto-layout` registration (line 552), with the import of the enum:

```java
        registerEnumParameterType("jipipe:ui:cache-indicator-view-mode",
                JIPipeCacheIndicatorViewMode.class,
                "Cache indicator view mode",
                "Determines how the cache state of output slots is displayed");
```

- [ ] **Step 5: Run the test to verify it passes**

Run: `mvn test -Dtest=JIPipeCacheIndicatorViewModeTest -pl jipipe-core`
Expected: PASS (all tests of the class, including Task 2's format test).

- [ ] **Step 6: Commit**

```bash
git add -A
git commit -m "feat(#1429): cache indicator view mode setting in the graph editor sheet"
```

---

### Task 4: Node UI badge rendering and the sizing contract

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/commons/nodeui/triggers/JIPipeDesktopGraphNodeUISlotActiveArea.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/commons/nodeui/JIPipeDesktopGraphNodeUI.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/grapheditor/commons/nodeui/JIPipeCacheIndicatorViewModeTest.java` (append)

**Interfaces:**
- Consumes: the enum and `formatCompactCount` (Task 2), `getCacheIndicatorViewMode()` (Task 3), the theme getters (Task 1).
- Produces: `JIPipeDesktopGraphNodeUISlotActiveArea.getCachedItemCount()` / `setCachedItemCount(Integer)` (null = not cached); statics `JIPipeDesktopGraphNodeUI.cacheBadgeNativeWidth(FontMetrics, String)` and `JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(FontMetrics, JIPipeCacheIndicatorViewMode, Integer)` (both native units; the zone guarantees `zone - badgeWidth >= 7`, i.e. at least the current 4px label gap plus the 3px geometry constant).

- [ ] **Step 1: Append the failing sizing contract tests**

Add to `JIPipeCacheIndicatorViewModeTest` (imports `java.awt.Canvas`, `java.awt.Font`, `java.awt.FontMetrics`):

```java
    private static FontMetrics fontMetrics() {
        return new Canvas().getFontMetrics(new Font(Font.DIALOG, Font.PLAIN, 10));
    }

    @Test
    void iconModeKeepsTheCurrentFixedZone() {
        assertEquals(22, JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(
                fontMetrics(), JIPipeCacheIndicatorViewMode.Icon, null));
        assertEquals(22, JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(
                fontMetrics(), JIPipeCacheIndicatorViewMode.Icon, 921));
    }

    /**
     * The compact zone is pre-sized: identical for every count, so nodes
     * never resize based on the count.
     */
    @Test
    void compactModeZoneIsIndependentOfTheCount() {
        FontMetrics fm = fontMetrics();
        int reference = JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(
                fm, JIPipeCacheIndicatorViewMode.CompactCount, null);
        for (int count : new int[]{0, 1, 921, 1300, 999999, Integer.MAX_VALUE}) {
            assertEquals(reference, JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(
                    fm, JIPipeCacheIndicatorViewMode.CompactCount, count),
                    "the compact zone must not depend on the count");
        }
    }

    /**
     * Sizing contract: the badge is right-aligned with minimum space to the
     * slot name. The slot geometry gives a label-to-badge gap of
     * zone - badgeWidth - 3, so zone - badgeWidth >= 7 guarantees a gap of at
     * least 4px for every count.
     */
    @Test
    void zoneGuaranteesMinimumSpaceToTheSlotName() {
        FontMetrics fm = fontMetrics();
        for (JIPipeCacheIndicatorViewMode mode : JIPipeCacheIndicatorViewMode.values()) {
            for (Integer count : new Integer[]{null, 0, 9, 921, 1300, 999999, Integer.MAX_VALUE}) {
                int zone = JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(fm, mode, count);
                assertTrue(zone >= 22, "the zone must be at least the legacy icon zone");
                if (mode == JIPipeCacheIndicatorViewMode.Icon) {
                    continue;
                }
                String label = count == null ? "0"
                        : (mode == JIPipeCacheIndicatorViewMode.CompactCount
                                ? JIPipeCacheIndicatorViewMode.formatCompactCount(count)
                                : Integer.toString(count));
                int badgeWidth = JIPipeDesktopGraphNodeUI.cacheBadgeNativeWidth(fm, label);
                assertTrue(zone - badgeWidth >= 7,
                        "the zone must reserve the badge width plus the minimum gap");
            }
        }
    }

    @Test
    void exactModeZoneAdaptsToTheCount() {
        FontMetrics fm = fontMetrics();
        assertEquals(22, JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(
                fm, JIPipeCacheIndicatorViewMode.ExactCount, null));
        int small = JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(
                fm, JIPipeCacheIndicatorViewMode.ExactCount, 9);
        int large = JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(
                fm, JIPipeCacheIndicatorViewMode.ExactCount, 1234567);
        assertTrue(large > small, "the exact zone must grow for longer counts");
    }
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn test -Dtest=JIPipeCacheIndicatorViewModeTest -pl jipipe-core`
Expected: FAIL (compile error: the statics do not exist).

- [ ] **Step 3: Store the cached item count per slot**

In `JIPipeDesktopGraphNodeUISlotActiveArea`, add the field and accessors:

```java
    private Integer cachedItemCount;

    /**
     * The number of data items stored in the output slot's cache, or null if
     * the slot is not cached. Only set for output slots.
     */
    public Integer getCachedItemCount() {
        return cachedItemCount;
    }

    public void setCachedItemCount(Integer cachedItemCount) {
        this.cachedItemCount = cachedItemCount;
    }
```

In `JIPipeDesktopGraphNodeUI.updateSlots()`:
- In the output loop (lines 1545-1549), set the count when cached:

```java
                if (cachedData != null && cachedData.containsKey(outputSlot.getName())) {
                    slotState.setSlotStatus(JIPipeDesktopGraphNodeUISlotStatus.Cached);
                    slotState.setCachedItemCount(cachedData.get(outputSlot.getName()).getRowCount());
                } else {
                    slotState.setSlotStatus(JIPipeDesktopGraphNodeUISlotStatus.Default);
                }
```

- In the compartment special case (lines 1558-1561), sum the queried tables' row counts:

```java
                    if (cachedData != null && !cachedData.isEmpty()) {
                        entry.getValue().setSlotStatus(JIPipeDesktopGraphNodeUISlotStatus.Cached);
                        int total = 0;
                        for (JIPipeDataTable table : cachedData.values()) {
                            total += table.getRowCount();
                        }
                        entry.getValue().setCachedItemCount(total);
                    }
```

(`getRowCount()` is a cheap size read; it does not load data.)

- [ ] **Step 4: Implement the static sizing functions**

In `JIPipeDesktopGraphNodeUI`, near the framework badge code:

```java
    /**
     * The width of a cache badge for the given label, in NATIVE units: the
     * label width in the given font plus horizontal padding.
     */
    public static int cacheBadgeNativeWidth(FontMetrics fontMetrics, String label) {
        return fontMetrics.stringWidth(label) + 8;
    }

    /**
     * The badge width of the widest possible compact label, in NATIVE units.
     * The compact format produces at most 4 characters; the reference set
     * covers every shape it can produce.
     */
    private static int compactBadgeReferenceNativeWidth(FontMetrics fontMetrics) {
        int max = 0;
        for (String label : new String[]{"999K", "9.9K", "999M", "9.9M", "999B", "9.9B"}) {
            max = Math.max(max, fontMetrics.stringWidth(label));
        }
        return max + 8;
    }

    /**
     * The width of the right-side indicator zone of an OUTPUT slot, in NATIVE
     * units, for the given view mode. Icon mode keeps the legacy 22px zone.
     * Compact mode reserves a fixed, count-independent zone so nodes never
     * resize based on the count. Exact mode reserves the measured badge width
     * of the slot's own count (22 when the slot is not cached and shows no
     * badge), so nodes may resize to fit the badge. Every result keeps the
     * badge right-aligned with a minimum gap to the slot name.
     */
    public static int outputIndicatorZoneNativeWidth(FontMetrics badgeFontMetrics,
                                                     JIPipeCacheIndicatorViewMode mode,
                                                     Integer cachedItemCount) {
        if (mode == JIPipeCacheIndicatorViewMode.Icon) {
            return 22;
        }
        if (mode == JIPipeCacheIndicatorViewMode.CompactCount) {
            return Math.max(22, compactBadgeReferenceNativeWidth(badgeFontMetrics) + 12);
        }
        if (cachedItemCount == null) {
            return 22;
        }
        return Math.max(22, cacheBadgeNativeWidth(badgeFontMetrics, Integer.toString(cachedItemCount)) + 12);
    }
```

- [ ] **Step 5: Run the test to verify the sizing contract passes**

Run: `mvn test -Dtest=JIPipeCacheIndicatorViewModeTest -pl jipipe-core`
Expected: PASS for the sizing tests (the Task 3 tests still pass; the class is complete).

- [ ] **Step 6: Wire the zone into `updateSize()`**

At the top of `updateSize()` (after the font metrics block, line 568):

```java
        JIPipeCacheIndicatorViewMode cacheIndicatorMode =
                JIPipeGraphEditorUIApplicationSettings.getInstance().getCacheIndicatorViewMode();
```

Replace the output slot width line (line 615) - input slots (line 594) stay unchanged:

```java
                double nativeWidth = secondaryFontMetrics.stringWidth(getDisplayedSlotLabel(slotState)) + 22
                        + (isDrawSlotIndicators()
                                ? outputIndicatorZoneNativeWidth(tertiaryFontMetrics, cacheIndicatorMode, slotState.getCachedItemCount())
                                : 0)
                        + 16;
```

- [ ] **Step 7: Draw the badge in `paintSlot()`**

Replace the cached branch of the indicator block (lines 1194-1201):

```java
            if (slotState.getSlotStatus() == JIPipeDesktopGraphNodeUISlotStatus.Cached) {
                JIPipeCacheIndicatorViewMode mode = JIPipeGraphEditorUIApplicationSettings.getInstance()
                        .getCacheIndicatorViewMode();
                if (mode == JIPipeCacheIndicatorViewMode.Icon) {
                    double iconX = originalStartX + slotWidth - 8 * zoom - 12 * zoom;
                    g2.drawImage(JIPipe.RESOURCES.getIcon12Inverted("actions/database.png").getImage(),
                            (int) Math.round(iconX),
                            (int) Math.round(centerY - 6 * zoom),
                            (int) Math.round(12 * zoom),
                            (int) Math.round(12 * zoom),
                            null);
                } else {
                    Integer count = slotState.getCachedItemCount();
                    int itemCount = count == null ? 0 : count;
                    String label = mode == JIPipeCacheIndicatorViewMode.CompactCount
                            ? JIPipeCacheIndicatorViewMode.formatCompactCount(itemCount)
                            : Integer.toString(itemCount);
                    paintCacheBadge(g2, originalStartX, slotWidth, centerY, label, itemCount > 0);
                }
            } else if (slotState.getSlot().isInput()) {
```

(the `else if` input branch keeps its body unchanged)

Add the badge painter and extract the luminance helper next to `paintFrameworkBadge`:

```java
    /**
     * Draws the cache count badge right-aligned inside the slot's indicator
     * zone, vertically centered. The badge width is the shared native
     * measurement times zoom (review ruling 20), so the drawn badge always
     * fits the zone reserved by {@code updateSize}. Green fill for caches
     * with items, the theme's cache-empty color for 0 rows.
     */
    private void paintCacheBadge(Graphics2D g2, double originalStartX, int slotWidth, int centerY, String label, boolean hasItems) {
        FontMetrics nativeTertiaryMetrics;
        if (getGraphics() != null) {
            nativeTertiaryMetrics = getGraphics().getFontMetrics(getNativeTertiaryFont());
        } else {
            nativeTertiaryMetrics = new Canvas().getFontMetrics(getNativeTertiaryFont());
        }
        double badgeWidth = cacheBadgeNativeWidth(nativeTertiaryMetrics, label) * zoom;
        double badgeHeight = 14 * zoom;
        double x = originalStartX + slotWidth - 8 * zoom - badgeWidth;
        double y = centerY - badgeHeight / 2.0;
        int ix = (int) Math.round(x);
        int iy = (int) Math.round(y);
        int iw = (int) Math.round(badgeWidth);
        int ih = (int) Math.round(badgeHeight);
        int arc = (int) Math.round(7 * zoom);

        Color fill = hasItems
                ? ThemeUtils.getCurrentStyle().getNodeSlotCached()
                : ThemeUtils.getCurrentStyle().getNodeSlotCacheEmpty();
        g2.setPaint(fill);
        g2.fillRoundRect(ix, iy, iw, ih, arc, arc);
        g2.setStroke(JIPipeDesktopGraphCanvasResources.STROKE_UNIT);
        g2.setPaint(getNodeBorderColor());
        g2.drawRoundRect(ix, iy, iw, ih, arc, arc);

        Font originalFont = g2.getFont();
        g2.setFont(zoomedTertiaryFont);
        FontMetrics zoomedTertiaryMetrics = g2.getFontMetrics();
        g2.setPaint(contrastingTextColor(fill));
        UIUtils.drawStringVerticallyCentered(g2, label,
                (int) Math.round(x + (badgeWidth - zoomedTertiaryMetrics.stringWidth(label)) / 2.0),
                centerY, zoomedTertiaryMetrics);
        g2.setFont(originalFont);
    }

    /**
     * A text color with contrast on the given fill: white on dark/mid colors,
     * black on light ones (simple luminance heuristic; the shared palettes
     * are mid-tone).
     */
    private static Color contrastingTextColor(Color fill) {
        float luminance = (0.2126f * fill.getRed() + 0.7152f * fill.getGreen() + 0.0722f * fill.getBlue()) / 255f;
        return luminance < 0.6f ? Color.WHITE : Color.BLACK;
    }
```

Replace the inline luminance lines in `paintFrameworkBadge` (lines 1421-1423) with `g2.setPaint(contrastingTextColor(chipColor));`.

- [ ] **Step 8: Tie the green bar to cached-with-data and wire the live updates**

In `paintOutputSlots` (line 1021), the bar only shows for cached slots with items (the 0-row node has no green bar, per the mockup):

```java
                    slotState.getSlotStatus() == JIPipeDesktopGraphNodeUISlotStatus.Cached
                            && slotState.getCachedItemCount() != null
                            && slotState.getCachedItemCount() > 0
                            ? ThemeUtils.getCurrentStyle().getNodeSlotCached() : null,
```

Cache-change debouncer (line 151) - exact mode must re-layout when a count changes; icon/compact modes recompute identical widths:

```java
        this.updateViewOnCacheUpdatedDebouncer = new StaticDebouncer(500, () -> updateView(false, true, true));
```

Settings subscription: in the constructor after the cache subscription (line 162):

```java
        JIPipeGraphEditorUIApplicationSettings.getInstance().getParameterChangedEventEmitter().subscribeWeak(this);
```

and in `onParameterChanged` (after line 547) a branch:

```java
        } else if ("cache-indicator-view-mode".equals(event.getKey())) {
            updateView(false, true, true);
```

(the node UI already implements `JIPipeParameterCollection.ParameterChangedEventListener`; the key is unique within this subscription)

- [ ] **Step 9: Run the full test class and the measurement neighbor**

Run: `mvn test -Dtest=JIPipeCacheIndicatorViewModeTest,ThemeStyleSlotColorsTest,QueryGraphFootprintTest -pl jipipe-core`
Expected: PASS (QueryGraphFootprintTest pins the headless off-view measurement against the new zone logic).

- [ ] **Step 10: Commit**

```bash
git add -A
git commit -m "feat(#1429): cache count badges with icon/compact/exact view modes"
```

---

### Task 5: Verification and manual UI checklist

**Files:** none (verification only)

- [ ] **Step 1: Compile everything**

Run: `mvn clean compile`
Expected: BUILD SUCCESS (check the exit code).

- [ ] **Step 2: Run the full available test set**

Run: `mvn test`
Expected: BUILD SUCCESS; surefire summary shows the new test classes passing (`JIPipeCacheIndicatorViewModeTest`, `ThemeStyleSlotColorsTest`) and no regressions. Judge by the exit code and the surefire summary, never by grepped quiet output.

- [ ] **Step 3: Manual UI checklist (the user verifies by eye in the running app)**

- Settings > UI > Graph editor shows "Cache indicator" with Icon / CompactCount / ExactCount, default CompactCount.
- Compact mode: every output slot reserves the badge zone; cached slots show a green badge with e.g. `921` / `1.3K`; cached-empty slots show a grey `0` badge and no green bar; uncached slots show no badge; node widths do not change when caches fill or clear.
- Exact mode: badges show exact counts; nodes grow/shrink to fit.
- Icon mode: unchanged legacy display.
- Badge sits right-aligned with a clear gap to the slot name at 50% / 100% / 200% zoom, in a light and a dark theme.
- Compartment output slots show a count badge.
- Switching the setting updates all open graphs immediately.

## Deferred minors ledger

- Dark-theme tuned variants of the three slot-state colors: the bundled dark styles ship the current (light) values, which is today's behavior. Deliberately out of scope; tune per theme in a follow-up if the user wants different dark values after seeing the result.
