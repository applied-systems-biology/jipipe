# Agent Placement Protocol Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Agents place nodes/notes only through a validated multi-step protocol: test (verdict + suggestion + capture) before commit, hard overlap prevention with a 1-cell border, zoom-locked coordinate frame, and explicit canvas expansion.

**Architecture:** A server-side geometry truth lives in a new `api/automation/placement` package (footprint cache, validator, suggester, validation ledger, view-access seam). The existing `add_node`/`move_node`/`create_note` operations are rewritten into tester/commit phases on top of it; `expand_canvas`/`crop_canvas` are new; `query_graph` gains additive footprint fields; the desktop integration implements the view seam (zoom, region render, drag-event invalidation).

**Tech Stack:** Java 21, Swing (headless-testable parts only), Jackson, JUnit 5, the existing MCP automation operation framework.

**Spec:** `docs/superpowers/specs/2026-11-24-agent-placement-protocol-design.md` (approved). The plan argues from the spec; executors read both.

## Global Constraints

- Grid cells are the wire unit everywhere; 1 cell = 25 px (`JIPipeDesktopGraphCanvasGrid.GRID_WIDTH/HEIGHT`). Never mix in pixels except inside the origin receipt (`cell_px: 25`).
- Every refusal is a THROWN exception (`IllegalArgumentException` / `IllegalStateException`), never an `{error}` payload (ruling 78c09a368e: payloads are wrapped as ok:true).
- Verdicts (`free`/`collides`) are normal tester responses, not errors. Only commit-phase refusals and gate refusals throw.
- The validator verdict path (cache lookup + rect arithmetic) must not require the EDT.
- No em dashes or en dashes anywhere (code, comments, docs, commits). Plain hyphens.
- Registration IDs are stable string literals.
- TDD per task: RED (run, record failure) then GREEN. Headless tests only: `JIPipe.ensureInstance()` in `@BeforeAll`, no Swing interaction tests, no `validate()` (use explicit layout if ever needed).
- Tests: `mvn test -pl jipipe-core -Dtest='<ClassName>'`; full suite before the final commit (~7 min, baseline 1886 green).
- GOTCHA: stale compiled classes produce phantom `NoSuchMethodError`/`NoClassDefFoundError`; delete the affected `jipipe-core/target/classes|test-classes` subpackage and rerun.
- Breaking schema changes get one-release deprecated aliases (old flat integer x/y on add_node/move_node/create_note keep working, responses carry `"deprecated": true`).
- Commit style: `feat(#1376): <summary>` with Reported/Root cause/Fix or design/body; stage ONLY files the task touched.
- Work directly on branch `1376-acp-client-and-ai-panel`.

## Review Focus

1. **Agent passes screen pixels as x/y** (e.g. 1720, the original field failure): the value is a legal grid cell, so the tester must return it verbatim as `requested`/`final` with the capture making the remoteness visible - never "helpfully" clamp it. Negative values are the only coordinate rejection. Test in Task 7 (`placeNodeKeepsHugeRequestedPositionsVerbatim`).
2. **Name-dependent node widths**: a node with long slot labels must occupy a wider footprint than one with short labels, and overlap verdicts must use the real cached footprint, not a constant. Tests in Task 1 (`footprintReflectsSlotLabelWidth`) and Task 2 (`verdictUsesTheCachedFootprint`).
3. **User drags a node between test and commit** (drags emit NO `GraphChangedEvent`, only the canvas update event): the commit must refuse as stale. Test in Task 4 (`canvasMoveInvalidatesTheLedger`), wired in Task 12.
4. **Empty compartment / no reference node**: the suggestion falls back to the compartment content's free edge and the capture region must not degenerate (zero-size). Tests in Task 3 (`suggestFromContentEdgeInAnEmptyCompartment`) and Task 6 (`captureRegionIsNeverDegenerate`).
5. **Two tested placements racing one spot**: the second commit's re-validation must refuse after the first wrote. Test in Task 7 (`secondCommitAtTheSameSpotRefusesAfterTheFirstWrote`).

---

### Task 1: Grid geometry types + node footprint cache

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/placement/GridPos.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/placement/GridRect.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/placement/NodeFootprintCache.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/placement/NodeFootprintCacheTest.java`

**Interfaces:**
- Produces: `record GridPos(int x, int y)`; `record GridRect(int x, int y, int width, int height)` with `GridRect expandedBy(int cells)`, `boolean intersects(GridRect)`, `Optional<GridRect> intersection(GridRect)`; `NodeFootprintCache.footprintOf(JIPipeNodeInfo info)` returning `Dimension` in grid cells (width from a real layout pass of an off-view node UI, height 3), and `NodeFootprintCache.invalidate()`.

- [ ] **Step 1: Write the failing tests** - `NodeFootprintCacheTest`: register two test node types (pattern: `SetParameterValueConversionTest`'s `JIPipeJavaNodeInfo` registration) - one with a 3-char input slot label, one with a 60-char slot label; assert `footprintOf` returns `height == 3` for both, the wide node's `width >` the narrow node's `width`, and two calls return equal values (cached, deterministic).
- [ ] **Step 2: Run** `mvn test -pl jipipe-core -Dtest='NodeFootprintCacheTest'` - Expected: FAIL (class absent).
- [ ] **Step 3: Implement.** Footprint measurement: instantiate the node UI the same way `JIPipeDesktopGraphCanvasUI` creates node UIs (find its production creation site), run its size/layout pass off-view (Swing font metrics work headless), ceil the pixel width to whole cells. Cache per node info id; `invalidate()` clears.
- [ ] **Step 4: Run** - Expected: PASS.
- [ ] **Step 5: Commit** `feat(#1376): placement geometry types and the node footprint cache`.

### Task 2: PlacementValidator

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/placement/PlacementValidator.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/placement/PlacementValidatorTest.java`

**Interfaces:**
- Consumes: `GridRect`, `NodeFootprintCache`.
- Produces: `PlacementValidator.validate(JIPipeGraph graph, java.util.UUID compartmentUUID, GridRect candidate, boolean candidateIsNote)` returning `Verdict` - `record Verdict(boolean free, List<Occupant> occupants)`, `record Occupant(String nodeId, GridRect rect)`. Algorithm-node rects are footprint + 1-cell border; when `candidateIsNote` only other notes' (unexpanded) rects count.

- [ ] **Step 1: Write the failing tests**: `touchingTheBorderCollides` (candidate exactly adjacent to an existing node's rect collides - the border is inclusive), `oneClearCellBetweenIsFree`, `verdictUsesTheCachedFootprint` (occupant rect equals the cached footprint expanded, and a wide-slot node blocks a spot a narrow node does not), `noteMaySitUnderAlgorithmNode`, `noteCollidesWithNote`. Build the graph headless: `JIPipeProject` + inserted nodes with `setNodeUILocationWithin`, same pattern as `ModificationOperationsTest`.
- [ ] **Step 2: Run** - Expected: FAIL.
- [ ] **Step 3: Implement** the rect set from the compartment's nodes (`getNodesWithinCompartment`, stored locations, cached footprints; text-box notes use their declared grid-width/grid-height parameters).
- [ ] **Step 4: Run** - Expected: PASS.
- [ ] **Step 5: Commit** `feat(#1376): the placement validator (footprints plus 1-cell border, notes vs notes)`.

### Task 3: PlacementSuggester

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/placement/PlacementSuggester.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/placement/PlacementSuggesterTest.java`

**Interfaces:**
- Consumes: `PlacementValidator`, `GridRect`, `GridPos`.
- Produces: `PlacementSuggester.suggest(JIPipeGraph graph, UUID compartmentUUID, GridRect footprint, String nearNodeId, String preferredSide)` returning `Suggestion` - `record Suggestion(GridPos pos, String reason)`. Walk order from the reference: predecessor -> left, successor -> right, else below the reference, else scan the next free rows outward; `nearNodeId == null` -> the compartment content's free edge (right of the content bounds + border, top-aligned with content start; content bounds empty -> (1, 1)).

- [ ] **Step 1: Write the failing tests**: `suggestsRightOfThePredecessor` (A -> new: pos right of A + border + 1, reason names A), `suggestsLeftOfTheSuccessor`, `fallsBackToBelowTheReference`, `skipsOccupiedRowsOutward`, `suggestFromContentEdgeInAnEmptyCompartment` (returns (1,1) with a content-edge reason), `suggestionIsAlwaysFree` (validate the returned spot: free).
- [ ] **Step 2: Run** - Expected: FAIL.
- [ ] **Step 3: Implement** the deterministic walk (tie-break by alias sort like `ArrangeOperations`).
- [ ] **Step 4: Run** - Expected: PASS.
- [ ] **Step 5: Commit** `feat(#1376): the placement suggester (fixed walk order, content-edge fallback)`.

### Task 4: Validation ledger

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/placement/PlacementLedgers.java` (static registry + ledger class)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/placement/PlacementLedgersTest.java`

**Interfaces:**
- Produces: `PlacementLedgers.forProject(String projectId, InstrumentationEventBus eventBus)` returning the per-project `PlacementValidationLedger` with `void markTested(String compartmentKey, String target, int x, int y)`, `boolean isFresh(String compartmentKey, String target, int x, int y)`, `void consume(String compartmentKey, String target, int x, int y)`, `void invalidateCompartment(String compartmentKey)`. The ledger subscribes the given event bus at creation: `GraphChangedEvent` -> `invalidateCompartment` for the event's graph's project key, and parameter-change events that affect a node name or note size -> the same. Registry entries are weak/evictable per project id (pattern: `AutomationProgressHandles`).

- [ ] **Step 1: Write the failing tests**: `commitRequiresAMatchingFreshEntry` (isFresh false before markTested), `consumeKillsTheEntry`, `graphChangeEventInvalidatesTheCompartment` (emit on the passed bus, entry stale), `parameterChangeEventInvalidatesTheCompartment`, `canvasMoveInvalidatesTheLedger` (call `invalidateCompartment` directly - this is the hook Task 12's drag wiring calls).
- [ ] **Step 2: Run** - Expected: FAIL.
- [ ] **Step 3: Implement** the registry + subscriptions (event bus emitter classes per `InstrumentationEventBus`).
- [ ] **Step 4: Run** - Expected: PASS.
- [ ] **Step 5: Commit** `feat(#1376): the placement validation ledger with graph, parameter, and canvas invalidation hooks`.

### Task 5: View-access seam + zoom gate

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/placement/PlacementViewAccess.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/placement/PlacementViews.java` (static holder: `get()`, `set(access)`, `clear()`; pattern: `ScreenshotOperations.setSource`)
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/placement/PlacementGate.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/placement/PlacementGateTest.java`

**Interfaces:**
- Produces: `interface PlacementViewAccess` - `Double compartmentZoom(String compartmentKey)` (null = no open view), `PlacementRender renderPlacementRegion(String compartmentKey, GridRect region, java.util.List<PlacementOutline> outlines)`, `void markProjectModified(String compartmentKey)`; `record PlacementRender(java.awt.image.BufferedImage image, GridPos gridOrigin, double scale)`; `record PlacementOutline(GridRect rect, String kind)` (`kind`: `proposed` red / `current` cyan). `PlacementGate.requireZoom100(String compartmentKey)` throws when `compartmentZoom != null && != 1.0`.

- [ ] **Step 1: Write the failing tests** (stub access): `zoomOtherThanOneIsRefused` (0.75 -> throws, message contains `current_zoom` and `100`), `noOpenViewPasses` (null), `zoomExactlyOnePasses`.
- [ ] **Step 2: Run** - Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** - Expected: PASS.
- [ ] **Step 5: Commit** `feat(#1376): the placement view-access seam and the 100 percent zoom gate`.

### Task 6: Placement capture

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/placement/PlacementCapture.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/placement/PlacementCaptureTest.java`

**Interfaces:**
- Consumes: `PlacementViews`, `GridRect`, `AutomationResults.choose(BufferedImage, String)` for the file write.
- Produces: `PlacementCapture.render(String projectId, String compartmentKey, GridRect testedRect, GridRect currentRectOrNull)` returning `ObjectNode` `{uri, origin: {x, y}, cell_px: 25, scale, region: {x, y, width, height}}`. Region = union(testedRect, currentRectOrNull) expanded by an 8-cell margin, clamped to never degenerate (minimum 4x4 cells). The image is written to the automation temp directory (never inline base64).

- [ ] **Step 1: Write the failing tests** (stub access returning a small image + origin): `captureResponseCarriesOriginCellPxScaleRegion`, `captureRegionIsNeverDegenerate` (tested spot at the content edge -> region >= 4x4), `captureAlwaysIncludesTheCurrentRectWhenMoving` (outlines list contains both kinds), `captureFileIsWrittenAndPathReturned`.
- [ ] **Step 2: Run** - Expected: FAIL.
- [ ] **Step 3: Implement** (region math + outline assembly + file write via `AutomationResults.choose`; the pixel drawing itself is the integration's `renderPlacementRegion`, Task 12).
- [ ] **Step 4: Run** - Expected: PASS.
- [ ] **Step 5: Commit** `feat(#1376): the placement capture (cropped region render, origin receipt, no inline base64)`.

### Task 7: add_node tester/commit rewrite

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/JIPipeAutomationAPI.java` (new `placeNode`, keep the old `addNode` as the legacy alias path)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/ModificationOperations.java` (AddNode)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/operations/PlaceNodeOperationTest.java`

**Interfaces:**
- Consumes: Tasks 1-6.
- Produces: `JIPipeAutomationAPI.placeNode(AutomationContext ctx, String compartmentId, String nodeTypeId, com.fasterxml.jackson.databind.JsonNode position, boolean commit, boolean capture, java.util.List<String> connectFrom, java.util.List<String> connectTo)` returning `ObjectNode` `{status, position: {requested, final, rounded}, footprint: {width, height}, suggestion: {x, y, reason}, capture?: {...}, placed?: true, connected?: [slot names], deprecated?: true}`. `position` = `{"x": int, "y": int}` or `{"near": nodeId, "side": "left"|"right"|"above"|"below"}`.

- [ ] **Step 1: Write the failing tests**: `testerReturnsVerdictSuggestionAndCaptureWithoutWriting` (node count unchanged), `collidesReturnsOccupants`, `placeNodeKeepsHugeRequestedPositionsVerbatim` (x=1720, y=2160 stays requested==final, no clamp), `negativeCoordinatesAreRejectedWithExpandHint`, `commitWithoutTestIsRefused` (message: validate first), `testThenCommitPlacesTheNode`, `secondCommitAtTheSameSpotRefusesAfterTheFirstWrote`, `nearSideResolvesThroughTheSuggester`, `connectFromWiresAfterTheWrite` (connect-to is symmetric), `legacyFlatIntegerXYStillWorksAndIsMarkedDeprecated`, `zoomGateRefusesWhenTheViewIsNotAt100Percent` (stub access zoom 0.5; the message instructs setting the view zoom via the zoom fire action).
- [ ] **Step 2: Run** - Expected: FAIL.
- [ ] **Step 3: Implement** `placeNode` (tester: gate -> parse position -> footprint -> negative check -> validate -> suggest -> capture -> `ledger.markTested`; commit: `isFresh` else throw -> re-validate -> create at final pos -> `consume` -> `markProjectModified` -> connect-from/to -> return) and the AddNode schema dispatch (flat `x`/`y` integers present -> legacy `addNode` + `"deprecated": true`; else the new path). Register nothing new (existing id `add_node`).
- [ ] **Step 4: Run** - Expected: PASS.
- [ ] **Step 5: Commit** `feat(#1376): add_node becomes the tested placement protocol (test, capture, commit)`.

### Task 8: move_node tester/commit rewrite

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/JIPipeAutomationAPI.java` (new `relocateNode`, keep `moveNode` legacy)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/ModificationOperations.java` (MoveNode)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/operations/MoveNodeOperationTest.java`

**Interfaces:**
- Consumes: Tasks 1-6; same response shape as `placeNode` plus `current: {x, y}`.
- Produces: `JIPipeAutomationAPI.relocateNode(AutomationContext ctx, String nodeId, JsonNode position, boolean commit, boolean capture)`; the capture carries BOTH outlines (proposed red, current cyan) when the current position differs.

- [ ] **Step 1: Write the failing tests**: mirror Task 7's cycle (`testerDoesNotMove`, `commitRequiresTest`, `testThenCommitMoves`, `captureCarriesCurrentOutlineRect`, `legacyAliasDeprecated`, `negativeRejected`, `zoomGateRefuses`).
- [ ] **Step 2: Run** - Expected: FAIL.
- [ ] **Step 3: Implement** (ledger key target = node id; on commit emit exactly one `GraphChangedEvent` after the write, per the a2bd56ab3b contract).
- [ ] **Step 4: Run** - Expected: PASS.
- [ ] **Step 5: Commit** `feat(#1376): move_node becomes the tested placement protocol`.

### Task 9: create_note tester/commit + note resize validation

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/ModificationOperations.java` (CreateNote)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/JIPipeAutomationAPI.java` (`placeNote` + a note-size guard in `setParameter`)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/operations/PlaceNoteOperationTest.java`

**Interfaces:**
- Consumes: Tasks 1-6. Notes validate only against other notes (Task 2 semantics); comment-kind footprints come from `NodeFootprintCache`, text-box footprints from their declared grid-width/grid-height.
- Produces: `JIPipeAutomationAPI.placeNote(ctx, compartmentRef, JsonNode noteParams, boolean commit, boolean capture)` (same response shape); `setParameter` on a note's `grid-width`/`grid-height` throws when the resized rect would overlap another note.

- [ ] **Step 1: Write the failing tests**: `noteTesterDoesNotWrite`, `noteCommitRequiresTest`, `noteCollidesOnlyWithNotes` (a note spot under an algorithm node is free), `commentKindFootprintComesFromTheCache`, `resizingANoteIntoAnotherNoteIsRefused` (setParameter path), `legacyCreateNoteAliasDeprecated`.
- [ ] **Step 2: Run** - Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** - Expected: PASS.
- [ ] **Step 5: Commit** `feat(#1376): notes join the placement protocol (create, move, resize validation)`.

### Task 10: expand_canvas + crop_canvas

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/CanvasOperations.java` (`ExpandCanvas`, `CropCanvas`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/JIPipeAutomationAPI.java` (`expandCanvas`, `cropCanvas`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/automation/AutomationPlugin.java` (register both ids `expand_canvas`, `crop_canvas`)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/operations/CanvasOperationsTest.java`

**Interfaces:**
- Produces: `JIPipeAutomationAPI.expandCanvas(ctx, compartmentRef, String side, int cells)` -> `ObjectNode {delta: {dx, dy}}`; shifts every node, note, edge control point, and the cursor-relevant stored state by (dx, dy) cells, emits exactly one `GraphChangedEvent`, marks the project modified, calls `PlacementLedgers.invalidateCompartment`; `cropCanvas(ctx, compartmentRef)` -> `{delta}` using the `crop(boolean)` normalization (min to a 1-cell margin, control points included), preserving the modified flag. Negative `cells` and sides other than left/top/both throw.

- [ ] **Step 1: Write the failing tests**: `expandLeftShiftsEverythingAndReportsDelta` (node at (5,5) -> (5+N,5); control points shifted; delta {dx:N, dy:0}), `expandTopShiftsVertically`, `expandEmitsExactlyOneGraphChangedEvent`, `expandInvalidatesTheLedger`, `cropNormalizesToTheOneCellMarginAndReportsDelta`, `cropPreservesTheModifiedFlag`, `negativeCellsOrUnknownSideThrow`.
- [ ] **Step 2: Run** - Expected: FAIL.
- [ ] **Step 3: Implement** (headless shift mirroring `moveSelection`'s negative-expansion branch and `crop`'s math; `registerAutomationOperation` in the plugin).
- [ ] **Step 4: Run** - Expected: PASS.
- [ ] **Step 5: Commit** `feat(#1376): expand_canvas and crop_canvas with reported deltas`.

### Task 11: query_graph footprints + arrange_nodes adaptive spacing

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/QueryOperations.java` (query_graph node objects)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/ArrangeOperations.java` (spacing)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/operations/QueryGraphFootprintTest.java` (extend `ArrangeOperationsTest` for spacing)

**Interfaces:**
- Produces: query_graph node objects gain additive `gridWidth`/`gridHeight` (cache; text-box notes report their declared size - same units `query_notes` already uses). Arrange spacing becomes `maxFootprint + border + gap` per axis instead of the fixed 380/160 constants; preview/commit contract unchanged.

- [ ] **Step 1: Write the failing tests**: `queryGraphReportsFootprints` (gridWidth/gridHeight present and matching the cache; omit-positions keeps them), `arrangeRespectsTheBorderWithWideNodes` (preview positions of a compartment containing a wide node are pairwise non-overlapping after border expansion).
- [ ] **Step 2: Run** - Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** - Expected: PASS (including the existing `QueryOperationsTest` and `ArrangeOperationsTest`).
- [ ] **Step 5: Commit** `feat(#1376): query_graph footprints and border-respecting arrange spacing`.

### Task 12: Desktop integration wiring

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/placement/PlacementOutlinePainter.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/automation/JIPipeDesktopMCPIntegration.java` (implement `PlacementViewAccess`, register via `PlacementViews.set`, wire drag invalidation)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/placement/PlacementOutlinePainterTest.java`

**Interfaces:**
- Consumes: Tasks 4-6. `PlacementOutlinePainter.paint(BufferedImage image, GridPos gridOrigin, double scale, List<PlacementOutline> outlines)` draws each outline INSIDE its rect: `proposed` = red, `current` = cyan, 3 px stroke (pure Java2D, deterministic, headless).
- Produces: the integration's `PlacementViewAccess` implementation at the existing `ScreenshotSource` site: `compartmentZoom` (read `JIPipeDesktopGraphCanvasUI.getZoom()`, null when no editor for that compartment is open), `renderPlacementRegion` (the existing full-canvas render machinery at scale 1.0, then `PlacementOutlinePainter`, then crop to the requested region; `gridOrigin` = the region's top-left in grid cells), `markProjectModified` (the project window workbench's `setProjectModified(true)`). Drag invalidation: subscribe every open compartment canvas's `getGraphCanvasUpdatedEventEmitter()` and call `PlacementLedgers.invalidateCompartment(projectKey, compartmentKey)` on update.

- [ ] **Step 1: Write the failing test**: `outlinePainterDrawsRedProposedAndCyanCurrent` (paint onto a small BufferedImage, assert the pixel colors at the rect borders are the expected red/cyan RGB, and the rect interior is untouched).
- [ ] **Step 2: Run** - Expected: FAIL.
- [ ] **Step 3: Implement** the painter, then the integration's access implementation + registration next to `ScreenshotOperations.setSource(integration)`, the emitter subscriptions, and the outline call inside `renderPlacementRegion`. Also verify the agent's gate RECOVERY path: `list_ui_actions` must expose a way to set the zoom to exactly 100 percent (the field session used zoom actions via `fire_action`); if only relative zoom steps exist, add an absolute `zoom` case to the fire action resolution so the gate refusal's instruction ("set the view zoom to 100 percent") is actionable.
- [ ] **Step 4: Run** - Expected: PASS. The on-screen appearance of the outlines is verified by the user by eye (no Swing interaction test).
- [ ] **Step 5: Commit** `feat(#1376): desktop wiring for placement view access, drag invalidation, and capture outlines`.

### Task 13: Full suite + ledger

**Files:**
- Modify: `docs/superpowers/specs/2026-11-23-desktop-fixes-queue.md` (item C: DONE with the design + plan + commit refs; note the remaining eyeball round)

- [ ] **Step 1: Run the full suite** `mvn test -pl jipipe-core` - Expected: green (baseline 1886 + the new tests).
- [ ] **Step 2: Update the ledger** (item C resolved; x/y model + auto-placer + multi-phase flow delivered; capture = the region render; the whole-graph `export_graph_image` item stays open).
- [ ] **Step 3: Commit** `docs(#1376): the placement protocol resolves ledger item C`.

## Out of scope (stays ledgered)

- The guidance cluster (F + K + J: environment queries, agent steering, MCP Skills) - separate design round, next.
- `export_graph_image` (whole-graph export beyond the placement region).
- The user's eyeball round for the capture outlines and the settings pages.
