# Toolbar UX Round 6 (Island Eye-Pass Fixes) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement the three round-6 island rulings: regular fixed side padding (dock-based spacing removed), white-filled chips on the gray strip, and chips stretched to one consistent height.

**Architecture:** One design-layer task touches the island renderer and the data viewer adoption; one verification task produces the evidence. No solver, flat-design, or dock-panel changes.

**Tech Stack:** Java 21, Swing, Maven multi-module, JUnit 5 (jipipe-core).

**Spec:** `docs/superpowers/specs/2026-11-29-dynamic-toolbar-design.md`, section "UX rulings round 6 (2026-12-01, third eye pass; binding amendments)". The plan argues from that section; executors read both. Visual authority: the approved mockup `/home/rgerst/Downloads/jipipe-dynamic-toolbar.png` (pixel-decoded: the gaps between chips measure the gray window background (235,236,240); the chip interiors are white (255,255,255)); and the real-app screenshot `/home/rgerst/Pictures/Screenshots/Screenshot_20261201_180522.png` (the defect set) plus `Screenshot_20261201_181116.png` (the "padding" zoom - the island is flush at the window edge, the dock cards sit in with a regular gap).

## Global Constraints

- Java 21; offline Maven only: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q ...` (the "No Duplicate Classes Allowed!" enforcer output about ACP package-info classes is pre-existing and non-fatal)
- No em or en dashes anywhere (code, comments, Javadoc, strings); plain hyphens only
- Measured sizes, never text-derived sizes; the 8 px side padding is an eye-pass constant (documented as such, single-sourced)
- No Swing structure tests: peer-free contracts only; the human verifies rendering by eye
- Flat design untouched; the solver untouched; PANEL mode untouched; the zoom-control component class untouched (the island shed/padding behavior stays in the design)
- Commit subjects carry `(#1400)`

## Review Focus

1. **White chip fill without "flow out":** the fill is a plain rounded rect bounded by the chip's own geometry; nothing paints outside the chip (the user explicitly warned about naive implementations flowing out at the edges). The fill must respect the chip border's arc and not bleed onto the strip background or the gap.
2. **Uniform chip height without breaking the definite-height contract or the solver:** the strip's inner height drives every chip's height; the measurement (preferred width) must stay stable; the chevron stays unboxed and vertically centered.
3. **Dock spacing fully removed:** the supplier/listener API is gone from the toolbar and the data viewer; nothing re-introduces dynamic padding; the flat default is byte-identical to before.

---

### Task 1: Island eye-pass fixes (fixed padding, white chips, uniform height)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarDesign.java` (the Island renderer: side padding, chip fill, chip stretch)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBar.java` (remove the padding supplier/listener API; compose the island row so chips take the strip's inner height)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/api/dataviewer/JIPipeDesktopDataViewerWindow.java` (remove the dock-derived padding suppliers, listeners, and their dispose unsubscription)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarDesignTest.java` (update the padding-pin and add the fill/height pins)

**Interfaces:**
- Removes: the island side-padding supplier/listener API from `JIPipeDesktopToolBar` (setters, the change listener, `notifyPaddingChanged`, and the data viewer's two dock-emitter subscriptions). Reintroduce a dynamic supplier only if a host later needs one (spec ruling 6.1).
- Produces (binding island constants, single-sourced in the design):
  - `SIDE_PADDING = 8` (the regular fixed padding; the eye-pass constant the user's "padding" zoom asks for - the same regular gap the dock cards sit in).
  - chip fill = the theme panel color (`ThemeUtils.getCurrentStyle().getPanelBackground()`), a plain rounded rect at the chip's geometry.
  - the strip's inner height drives every chip's height (uniform), with the chevron vertically centered.

**Presentation rules (binding):**

1. **Fixed side padding (ruling 6.1).** The island's left/right paddings become a single fixed design constant `SIDE_PADDING = 8`. Delete the supplier-with-listener API and the data viewer's dock-derived wiring (the two dock-emitter subscriptions and their dispose unsubscription). The solver's available width still subtracts the paddings exactly once (now the constant). The flat design keeps 0 side padding and is otherwise unchanged.
2. **White-filled chips (ruling 6.2).** The island strip keeps the gray window background (no change to the toolbar's own background). Every chip - the expanded group wrapper and the collapsed menu button - is filled with the theme panel color (white) as a plain rounded rect at the chip's own geometry, inside the chip's existing border. The fill must not paint outside the chip (no flow onto the gap or the strip edge). Paint the fill as a ROUNDED RECT (the chip's own arc), not as an opaque square component background: a square opaque fill bleeds past the arc at the corners - exactly the "flows out" case the user warned about. Concretely: the island's chip decoration carries the paint (a small custom border or the design's own paint pass: fill round rect in the panel color, then the border line), and the chip components stay non-opaque. The zoom control's shed (border replaced by inner padding) stays as is; the white chip fill now shows behind the zoom control, so re-check the zoom chip still reads correct (the control's opaque white panel background is shed in island - confirm the shed is still needed or now redundant, and note the choice in a comment).
3. **Uniform chip height (ruling 6.3).** The strip's inner height is the max of the decorated entries' preferred heights (the zoom chip defines it today); every chip entry then takes that inner height (preferred AND maximum), so all chips in a row are the same height regardless of their per-content preferred heights. The chevron stays unboxed and vertically centered. The definite row-height contract is preserved (row height = inner height + 2 x vertical padding; it is the chip height that is made uniform, not a new row-height formula).

- [ ] **Step 1: Write/adjust the peer-free tests** in `JIPipeDesktopToolBarDesignTest`:
  - Replace the padding-supplier pin with a fixed `SIDE_PADDING` pin (the island border's left/right insets equal the constant; the solver available width subtracts it).
  - Add a chip-fill pin: the design exposes the chip fill color (e.g. `Island.chipFillColor()`) and it equals the theme panel color (`ThemeUtils.getCurrentStyle().getPanelBackground()`); and the chip border/fill type is the round-rect paint (assert the component's border identity or the design's flag - choose the representation that is testable without a peer).
  - Add a uniform-height pin: the decoration path takes an inner height and sets it on the entry's preferred AND maximum height, regardless of the entry's original content height (build two entries with different preferred heights, run the decoration with the same inner height, assert both end at that height).
- [ ] **Step 2: Run the focused tests to verify the new/changed ones fail first** (the padding-supplier pin now references removed API; the fill/height pins fail before implementation).
- [ ] **Step 3: Implement** the three rules (design constants, chip fill, chip stretch; remove the supplier/listener API; update the data viewer).
- [ ] **Step 4: Run the focused tests to verify green**: `mvn -q -pl jipipe-core -o test -Dtest='JIPipeDesktopToolBar*Test,JIPipeDesktopZoomControlUITest' -DfailIfNoTests=false`. All pre-existing tests pass; the padding-supplier test is updated to the fixed constant.
- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/ \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/api/dataviewer/JIPipeDesktopDataViewerWindow.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarDesignTest.java
git commit -m "fix(#1400): island eye-pass - fixed padding, white chips, uniform chip height"
```

---

### Task 2: Verification and close-out

**Files:** none (verification only). The controller handles the push and the work-item handoff note.

**Interfaces:** Consumes Task 1; produces verification evidence.

- [ ] **Step 1: Full core suite**: `mvn -q -pl jipipe-core -o test` -> 0 failures (baseline 2363 run / 2 pre-existing skips; adjust for the updated padding test). Full reactor: `mvn -q -o compile -DskipTests` (timeout 600000 ms, never abort mid-run).
- [ ] **Step 2: Xvfb screenshot pass** of the island host (the /tmp `IslandCapture` harness used in round 5, invocation in the round-5 task-4 report) under `xvfb-run -a`. Write PNGs to `.superpowers/sdd/2026-12-02-toolbar-round-6-island-eye-pass/screenshots/`. Inspect and describe: (a) the regular fixed left/right padding (island inset from the window edge, like the dock cards), (b) white-filled chips on the gray strip (the gaps between chips stay gray, nothing flows out at the edges), (c) uniform chip heights across the row, (d) the zoom chip still reads correct, (e) the chevron unboxed and centered. If the harness is unavailable, note it.
- [ ] **Step 3: Report** (no commit): suite numbers, compile result, screenshot findings; the controller pushes and posts the handoff note.
