# OpenCV retirement (#1477, milestone "OpenCV retirement") Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Port the OpenCV-exclusive nodes to JIPipe-native implementations, then retire `jipipe-plugin-opencv` entirely (plugin, `OpenCvImageData`, viewer, conversions, bytedeco bridge, IJ-OpenCV update-site dependency, `OpenCVFramework`), migrating saved `opencv-*` node ids onto the native replacement nodes at load time.

**Architecture:** New native nodes land in `jipipe-plugin-ij-algorithms` (ImagePlus-based, per-slice iteration) and keep the legacy parameter keys. Saved projects migrate at load: the plugin registers id migrations on the service components (core API, mirroring `registerMetadataObjectType`'s alternative-id precedent), and `JIPipeGraph.nodesFromJson` rewrites the six `opencv-*` node ids plus the `opencv-image` slot datatype id to the native replacements, so no opencv-specific code (classes, stubs, datatype, framework) survives. Then the opencv module and all packaging references are deleted. The duplicate-jar root cause (bytedeco 4.9.0-1.5.10 pom vs 3.4.2-1.4.2 template jars, javacpp 1.5.x vs 1.4.x API) disappears with the module; the template jars are removed in the distribution-files repo and republished.

**Tech Stack:** Java 21, Maven multi-module, JUnit 5 (`JIPipe.ensureInstance()` + manual `JIPipeSingleIterationStep` harness pattern), ImageJ1 (`ij.*`), ImageJ Legacy Patcher `LauncherSessionListener` (already present in the target modules), Python 3 for dist script regeneration.

**Spec:** https://asb-git.hki-jena.de/RGerst/jipipe/-/work_items/1477 (settled decision 2026-12-09: retire entirely; ports land first) and milestone https://asb-git.hki-jena.de/RGerst/jipipe/-/milestones/20. User rulings this session: one MR (ports + removal), ShiftMap dropped, ports into `jipipe-plugin-ij-algorithms`, `OpenCVFramework` removed too.

## Global Constraints

- Branch `1477-opencv-retirement` cut from `master`; one MR; milestone `OpenCV retirement` (milestone_id 32); label `semver::major` (breaking change). Never bump POM versions by hand.
- No em dashes or en dashes anywhere (code, comments, docs, UI strings).
- Never assume text sizes; not relevant here (no text-measuring UI work).
- Registered ids are stable string literals. New ids: `ij1-filter-bilateral2d`, `ij1-inpaint-telea2d`, `ij1-inpaint-ns2d`, `ij1-generate-gabor-kernel2d`, `ij1-generate-gaussian-kernel2d`. Migrated legacy ids (rewritten at load, never registered): `opencv-convert-depth`, `opencv-convert-type`, `opencv-filter-bilateral`, `opencv-generate-gabor`, `opencv-generate-gaussian`, `opencv-photo-inpainting`; migrated legacy datatype id: `opencv-image` -> `imagej-imgplus`.
- `jipipe-plugin-ij-algorithms` nodes must keep the legacy parameter keys and enum constant names of the nodes they replace (`sigma-color`, `sigma-space`, `border-type`, `diameter`, `width`, `height`, `sigma`, `theta`, `lambd`, `gamma`, `psi`, `size`, `radius`; `OpenCvBorderType` value names) so the id migration transfers saved values verbatim.
- Tests: no Swing/structure tests; non-trivial logic gets tests (this plan has: bilateral numerics, inpainting numerics, kernel generator formulas, registry contracts). Every test class in a module that touches `ij.*` or `JIPipe.ensureInstance()` runs after the module's existing `LauncherSessionListener` (already registered in `jipipe-plugin-ij-algorithms` and `jipipe-launcher` test resources - do not touch it).
- The OpenCV algorithm implementations are ported from the pinned OpenCV 4.9.0 sources (bytedeco 4.9.0-1.5.10): `imgproc/src/gaussian.cpp` (`getGaussianKernel`, `getGaborKernel`), `photo/src/inpaint.cpp` (Telea FMM), `photo/src/npr.cpp` (`NavierStokes`), `imgproc/src/bilateral_filter.simd.hpp` (`bilateralFilter`). Behaviors must match the OpenCV outputs so the behavior-comparison tests are meaningful.
- `mvn` builds from the repo root; test single classes with `mvn test -pl <module> -am -Dtest=<Class>`. Check exit codes / surefire summaries, never grepped quiet output (incident 2026-12-03).
- The user's rolling instance at `~/.local/share/JIPipeLauncher/instances/snapshot/` is read-only reference. Packaged-launcher testing copies it or uses the fresh build output; never modify the live instance.

## Review Focus

1. **A saved pipeline that mixes opencv and non-opencv nodes must survive the upgrade**: the id migration rewrites the six opencv node ids to their native replacements at load, rewires slot types (`opencv-image` -> the slot type of the replacement), and leaves all non-opencv nodes untouched. Pinned by `OpenCvNodeIdMigrationTest.testSavedGraphLoadsMigrated` (migration task).
2. **The old ids must not resurface in node search**: with no stub classes registered, search cannot return them; the launcher `SearchNodesRankingTest` query "inpaint" must return `ij1-inpaint-telea2d`/`ij1-inpaint-ns2d` (guard stays in the plan to catch accidental stub reintroduction).
3. **Inpainting on a mask that touches the image border must not loop forever or read out of bounds** (the FMM band must start from the mask boundary and the heap must drain). Pinned by `Inpaint2DAlgorithmTest.testBorderTouchingMaskTerminates` (inpainting task).
4. **Bilateral filter must not flip or shift the image** (border handling in the brute-force window). Pinned by `BilateralFilter2DAlgorithmTest.testConstantImageStaysConstant` and `testEdgeIsPreserved` (bilateral task).
5. **The packaged launcher must start without the opencv warning and without any new registry/validation errors** (the user-mandated real-package test). Pinned by the Task 8 verification steps, recorded in the task report.

---

### Task 1: Native bilateral filter node (`ij1-filter-bilateral2d`)

**Files:**
- Create: `plugins/jipipe-plugin-ij-algorithms/src/main/java/org/hkijena/jipipe/plugins/imagejalgorithms/nodes/blur/BilateralFilter2DAlgorithm.java`
- Modify: `plugins/jipipe-plugin-ij-algorithms/src/main/java/org/hkijena/jipipe/plugins/imagejalgorithms/ImageJAlgorithmsPlugin.java` (register next to the other `ij1-blur-*` ids, line ~1377)
- Test: `plugins/jipipe-plugin-ij-algorithms/src/test/java/org/hkijena/jipipe/plugins/imagejalgorithms/nodes/blur/BilateralFilter2DAlgorithmTest.java`

**Interfaces:**
- Consumes: `JIPipeSimpleIteratingAlgorithm`, `ImagePlusData`, `ImageJIterationUtils.generateForEachIndexedZCTSlice(ImagePlus, BiFunction<ImageProcessor, ImageSliceIndex, ImageProcessor>, JIPipeProgressInfo)` (same pattern as `GaussianBlur2DAlgorithm`).
- Produces: node id `ij1-filter-bilateral2d`, class `BilateralFilter2DAlgorithm` with parameters `sigma-color` (double, 75), `sigma-space` (double, 75), `diameter` (int, 15), `border-type` (public enum `BilateralBorderType` in `nodes/blur/` with the old `OpenCvBorderType` constant names, `Reflect101` default). Task 4's migration map references this id.

- [ ] **Step 1: Port the exact OpenCV semantics.** Read `bilateralFilter` in OpenCV 4.9.0 `imgproc/src/bilateral_filter.simd.hpp` (fetch from https://raw.githubusercontent.com/opencv/opencv/4.9.0/modules/imgproc/src/bilateral_filter.simd.hpp) and `OpenCvBorderType.java` in the old plugin for the border values. Native semantics: per-pixel weighted sum over the `diameter x diameter` window (OpenCV uses an odd square window of size `diameter` when `diameter > 0`, else `cvRound(sigmaSpace * 1.5) * 2 + 1`); color weight `exp(-|I(c) - I(i)|^2 / (2 * sigmaColor^2))` computed on 0..255-normalized values for 8-bit (port the exact `color_space_scale` factors for 8U and 32F from the source), spatial weight `exp(-(dx^2+dy^2)/(2*sigmaSpace^2))`. Border: `Constant` pads 0, `Replicate` clamps coordinates, `Reflect` and `Reflect101` mirror with/without edge duplication (the old plugin's `OpenCvBorderType` values 0/1/2/4). The border enum must be public (`BilateralBorderType` in `nodes/blur/`, the old `OpenCvBorderType` constant names `Constant`, `Replicate`, `Reflect`, `Reflect101`, optional `Wrap`, -1 means "use OpenCV's default `Reflect101`", matching the old default): javacpp enum values deserialize by name into the parameter, so the enum must stay public for the value transfer to work. Implementation lives in the node class as private static methods (no separate util class: YAGNI, single consumer).
- [ ] **Step 2: Write the failing test.** Pattern: `AutoThreshold2D16UAlgorithmTest` (`JIPipe.createNode`, wire `JIPipeSingleIterationStep` via `node.getInputSlot("Input").addData(new ImagePlusData(image), new JIPipeMutableDataContext(), progress)`, `iterationStep.setInputData(...)`, `node.runIteration(...)`). Assertions:
  - `testConstantImageStaysConstant`: 16x16 8-bit constant 100, diameter 5, sigma 75/75: every output pixel == 100.
  - `testEdgeIsPreserved`: left half 0, right half 255, sigma color 30, diameter 9: after filtering, the pixel 2 px left of the edge stays dark (< 25) and 2 px right stays bright (> 230), while a box-blurred comparison would be ~127 (use plain value assertions, no ImageJ blur comparison).
  - `testBorderTouchingRegionDoesNotThrow`: constant image, diameter 5, each `BilateralBorderType` value: no exception, output size 16x16.
- [ ] **Step 3: Run test, verify FAIL** (`mvn test -pl plugins/jipipe-plugin-ij-algorithms -am -Dtest=BilateralFilter2DAlgorithmTest`; expect compile error: class missing).
- [ ] **Step 4: Implement the node** per Step 1. Annotations copied from the old `BilateralFilterAlgorithm` where type-compatible: `@SetJIPipeDocumentation(name = "Bilateral filter 2D", description = <old text adapted: mention it replaces the retired OpenCV bilateral filter>)`, `@ConfigureJIPipeNode(function = FilteringFunction.class, framework = ImageJ1Framework.class, spatialDimensions = {SPATIAL_2D})`, slots `ImagePlusData` "Input"/"Output". Register in `ImageJAlgorithmsPlugin.registerImageJAlgorithms()` next to the blur ids with icon `JIPipe.RESOURCES.getIcon16URL("actions/insert-math-expression.png")`.
- [ ] **Step 5: Run test, verify PASS** (same command; also run the module gate `mvn test -pl plugins/jipipe-plugin-ij-algorithms -am -Dtest=TaxonomyConversionReportTest -Djipipe.taxonomy.report.module=org.hkijena.jipipe.plugins.imagejalgorithms`).
- [ ] **Step 6: Commit** `feat(#1477): native bilateral filter 2D node`

### Task 2: Native inpainting nodes (`ij1-inpaint-telea2d`, `ij1-inpaint-ns2d`)

**Files:**
- Create: `plugins/jipipe-plugin-ij-algorithms/src/main/java/org/hkijena/jipipe/plugins/imagejalgorithms/nodes/inpaint/Inpaint2DAlgorithm.java` (abstract base with the numerics)
- Create: `plugins/jipipe-plugin-ij-algorithms/src/main/java/org/hkijena/jipipe/plugins/imagejalgorithms/nodes/inpaint/InpaintTelea2DAlgorithm.java`
- Create: `plugins/jipipe-plugin-ij-algorithms/src/main/java/org/hkijena/jipipe/plugins/imagejalgorithms/nodes/inpaint/InpaintNavierStokes2DAlgorithm.java`
- Modify: `ImageJAlgorithmsPlugin.java` (register both ids)
- Test: `plugins/jipipe-plugin-ij-algorithms/src/test/java/org/hkijena/jipipe/plugins/imagejalgorithms/nodes/inpaint/Inpaint2DAlgorithmTest.java`

**Interfaces:**
- Consumes: `JIPipeIteratingAlgorithm` with two inputs (pattern: old `InpaintingAlgorithm`), `ImagePlusData`, `ImagePlusGreyscaleMaskData` (8-bit mask, non-zero = fill), `ImageJIterationUtils.generateForEachIndexedZCTSlice`.
- Produces: node ids `ij1-inpaint-telea2d` and `ij1-inpaint-ns2d`; parameter `radius` (int, 3) on both; static entry points on the base class `static void inpaintTelea(FloatProcessor image, ByteProcessor mask, int radius)` and `static void inpaintNavierStokes(FloatProcessor image, ByteProcessor mask, int radius)` (mask non-zero = fill, image modified in place; used by the nodes and directly by the test).

- [ ] **Step 1: Port the exact OpenCV 4.9.0 numerics.** Fetch and read https://raw.githubusercontent.com/opencv/opencv/4.9.0/modules/photo/src/inpaint.cpp (Telea: `icvTeleaInpaintFMM`, the `HEAP`/`BAND` FMM with the eikonal `solveEikonal` and the gradient-inpainting `inpaint_point` with the radius-weighted contribution of known neighbors; flags `KNOWN=0, INSIDE=1, BAND=2`, `int_t`/`float_t` sentinel range ±1e6) and https://raw.githubusercontent.com/opencv/opencv/4.9.0/modules/photo/src/npr.cpp (`icvTeleaInpaintFMM` reuse for NS: `NavierStokesInpaintPoint` with the Laplacian/divergence rotation form). Implement both in `Inpaint2DAlgorithm` as static methods operating on `FloatProcessor` + `ByteProcessor`. Termination invariant (Review Focus 3): the FMM heap drains (every INSIDE pixel is promoted to BAND and processed exactly once); the mask is dilated-read via the same bounds checks as OpenCV (`if (x - r >= 0 && ...)` guards around the neighborhood). 5D handling: the node iterates ZCT slices; the mask image is used per-slice (expand a 1-slice mask across all slices like the old `OpenCvImageUtils.toMask(maskImage.getImageOrExpand(index))` behavior - read `ImageJIterationUtils` and reuse the JIPipe mask utilities the watershed nodes use for mask expansion).
- [ ] **Step 2: Write the failing test.** Cases:
  - `testHoleGetsFilledWithSurroundings`: 33x33 FloatProcessor constant 0 except a centered 5x5 block of value 255 masked by a 9x9 mask; radius 5: after `inpaintTelea`, every formerly-masked pixel is < 1 (near-surrounding constant); same for `inpaintNavierStokes`.
  - `testBorderTouchingMaskTerminates`: 16x16 image, mask = entire first column (touches border), radius 3: both methods return within the JUnit default timeout (`assertTimeoutPreemptively(java.time.Duration.ofSeconds(10), ...)`) and no array index exception.
  - `testUnmaskedPixelsUnchanged`: random-ish deterministic image (LCG), small center mask: all unmasked pixels identical before/after (both methods).
  - `testGradientFill`: horizontal gradient 0..255 with a masked 5x5 center block, radius 5: inpainted region's row-wise mean increases monotonically left-to-right within tolerance 10 (the fill follows the gradient, not a flat patch).
- [ ] **Step 3: Run test, verify FAIL** (`mvn test -pl plugins/jipipe-plugin-ij-algorithms -am -Dtest=Inpaint2DAlgorithmTest`).
- [ ] **Step 4: Implement the numerics and the two nodes.** `InpaintTelea2DAlgorithm` / `InpaintNavierStokes2DAlgorithm` extend the abstract base; only the method selection differs (template-method: base has the abstract `inpaint` call). Annotations: `@SetJIPipeDocumentation(name = "Inpaint image (Telea) 2D", description = <old node text adapted: fills masked areas from surrounding image information; replaces the retired OpenCV inpainting node, Telea method>)` (and the NS variant; cite the Telea 2004 paper / Bertalmio 2001 in `@AddJIPipeCitation`). `@ConfigureJIPipeNode(function = PreprocessingFunction.class, framework = ImageJ1Framework.class, spatialDimensions = {SPATIAL_2D})`. Slots: input "Input" `ImagePlusData`, input "Mask" `ImagePlusGreyscaleMaskData`, output "Output" `ImagePlusData`. `supportsParallelization() = false` (matches the old node: native buffers are not thread-safe across slices). Register both ids with icon `JIPipe.RESOURCES.getIcon16URL("actions/bandage.png")`.
- [ ] **Step 5: Run test, verify PASS** (same command + module taxonomy gate as Task 1 Step 5).
- [ ] **Step 6: Commit** `feat(#1477): native inpainting nodes (Telea and Navier-Stokes)`

### Task 3: Native kernel generator nodes (`ij1-generate-gabor-kernel2d`, `ij1-generate-gaussian-kernel2d`)

**Files:**
- Create: `plugins/jipipe-plugin-ij-algorithms/src/main/java/org/hkijena/jipipe/plugins/imagejalgorithms/nodes/generate/GenerateGaborKernel2DAlgorithm.java`
- Create: `plugins/jipipe-plugin-ij-algorithms/src/main/java/org/hkijena/jipipe/plugins/imagejalgorithms/nodes/generate/GenerateGaussianKernel2DAlgorithm.java`
- Modify: `ImageJAlgorithmsPlugin.java` (register both ids next to `ij1-generate-filter-kernel`, line ~492)
- Test: `plugins/jipipe-plugin-ij-algorithms/src/test/java/org/hkijena/jipipe/plugins/imagejalgorithms/nodes/generate/KernelGeneratorAlgorithmTest.java`

**Interfaces:**
- Consumes: `JIPipeSimpleIteratingAlgorithm`, `FloatProcessor`, `ImagePlus2DGreyscale32FData` (exists: `plugins/jipipe-plugin-imagejdatatypes/.../datatypes/d2/greyscale/ImagePlus2DGreyscale32FData.java` - verify the exact package during implementation).
- Produces: node ids `ij1-generate-gabor-kernel2d` (params `width` 21, `height` 21, `sigma` 5.0, `theta` 0.0, `lambd` 10.0, `gamma` 1.0, `psi` 0.0), `ij1-generate-gaussian-kernel2d` (params `size` 5, `sigma` 0 = compute from size as `0.3*((size-1)*0.5 - 1) + 0.8`). Both output a single 32-bit float greyscale 2D image on slot "Kernel" (matching `GenerateStructureElement2DAlgorithm`'s output naming; `dataSourceMenuLocation = ImagePlusData.class`, `function = ImageDataFunction.class`, `framework = ImageJ1Framework.class`, same as the structure element node).

- [ ] **Step 1: Port the exact OpenCV 4.9.0 formulas.** Fetch and read https://raw.githubusercontent.com/opencv/opencv/4.9.0/modules/imgproc/src/gaussian.cpp: `getGaussianKernel` (sigma <= 0 computes `0.3*((ksize-1)*0.5 - 1) + 0.8`; fixed coefficients for small sizes when sigma <= 0 and ksize is small - implement the general formula for sigma > 0 and the OpenCV small-kernel fixed table for the sigma==0 branch exactly as the source does) and `getGaborKernel` (`xmax=(width-1)/2`, `ymax=(height-1)/2`, `x = cs*(j-xmax) + sn*(i-ymax)`, `y = -sn*(j-xmax) + cs*(i-ymax)`, `v = exp(-(x*x+y*y)/(2*sigma*sigma)) * cos(2*CV_PI*x/lambd + psi)`; OpenCV scales spatial coords by `gamma` as `x` and `y` over `gamma` - port exactly from source). The old OpenCV node produced a `ksize x 1` column vector for Gaussian: keep that shape (width 1, height size) for drop-in parity, and document it. Gabor: `width x height` kernel.
- [ ] **Step 2: Write the failing test.** Cases:
  - `testGaussianKernelNormalizes`: size 7, sigma 1.5: kernel is 1x7, sum within 1e-3 of 1.0, peak at center.
  - `testGaussianKernelDefaultSigmaFormula`: size 5, sigma 0: center value equals the analytic value of the formula `0.3*((5-1)*0.5-1)+0.8` Gaussian (compute expected in the test with the same formula, assert center coefficient matches within 1e-9).
  - `testGaborKernelGeometry`: width 21, height 21, sigma 5, theta 0, lambd 10, gamma 1, psi 0: kernel dims 21x21; the value at (10,10) (center) is maximal and positive; the value at (10, 10+5) (half wavelength along y for theta=0: OpenCV's `x` coordinate runs along j for theta=0 - assert the orientation matches the ported formula, i.e. oscillation along the axis the source says) crosses zero at roughly half the wavelength (sign flip within rows 10±3); corners decay to near zero (< 1e-3 of the peak) for the given sigma.
  - `testNodesRunEndToEnd`: both nodes via the `JIPipe.createNode` + `JIPipeSingleIterationStep` harness (no inputs; run `runIteration`; output row count 1, correct bit depth 32).
- [ ] **Step 3: Run test, verify FAIL.**
- [ ] **Step 4: Implement both nodes** (float math only, no external deps). Register the ids with icon `JIPipe.RESOURCES.getIcon16URL("actions/morphology.png")`.
- [ ] **Step 5: Run test, verify PASS** (same commands + module taxonomy gate).
- [ ] **Step 6: Commit** `feat(#1477): native Gabor and Gaussian kernel generator nodes`

### Task 4: Registry-level id migration API + the opencv id migrations

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/nodes/JIPipeNodeIdMigration.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/data/JIPipeDataTypeIdMigration.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/service/components/JIPipeNodesServiceComponent.java` (migration registry next to `unregister`, ~line 370)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/service/components/JIPipeDatatypesServiceComponent.java` (migration registry next to `unregister`, ~line 276)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/JIPipeDefaultJavaPlugin.java` (two registration helpers next to `registerMetadataObjectType`'s alternative-id precedent, ~line 742)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/nodes/JIPipeGraph.java` (`nodesFromJson`, ~lines 1178-1189: migrate before the unknown-id check)
- Modify: `plugins/jipipe-plugin-ij-algorithms/src/main/java/org/hkijena/jipipe/plugins/imagejalgorithms/ImageJAlgorithmsPlugin.java` (register the opencv migrations in `register()`/`postprocess()` - the same method that registers the native nodes)
- Test: `plugins/jipipe-plugin-ij-algorithms/src/test/java/org/hkijena/jipipe/plugins/imagejalgorithms/OpenCvNodeIdMigrationTest.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/nodes/idmigration/NodeIdMigrationRegistryTest.java`
- Modify: `jipipe-core/src/main/resources/org/hkijena/jipipe/api/nodes/taxonomy/tags/curated-node-tags.json`: re-key the six `opencv-*` tag entries onto the native replacement ids (the file is a lookup that tolerates unknown ids, so the old entries are inert, but re-keying carries the audited search vocabulary over to the new nodes; drop entries whose target has no sensible mapping).
- Modify: `jipipe-launcher/src/test/java/org/hkijena/jipipe/launcher/SearchNodesRankingTest.java` (Review Focus 2 guard: "inpaint" returns the native nodes)

**Interfaces:**
- Consumes: the native ids from Tasks 1-3; `JIPipeGraph.nodesFromJson`; `JIPipeNodeInfo` / `JIPipeDataInfo` (for the optional migrator hook); `JIPipeValidationReportContext` for the migration note.
- Produces (core API, mirrors `registerMetadataObjectType(..., alternativeIds)`):
  - `JIPipeNodeIdMigration`: final class, private constructor, holding `fromId`, `toId`, and the optional `JIPipeNodeMigration` functional interface (`void migrate(JIPipeGraphNode node, JsonNode serializedNodeJson)`). A no-op migrator is `null`.
  - `JIPipeDataTypeIdMigration`: final class, private constructor, holding `fromId`, `toId` only (the slot datatype id rewrite is structural; no per-value hook).
  - `JIPipeNodesServiceComponent`: `Map<String, JIPipeNodeIdMigration> registeredNodeIdMigrations` (LinkedHashMap), `public void registerNodeIdMigration(JIPipeNodeIdMigration migration)`, `public void unregisterNodeIdMigration(JIPipeNodeIdMigration migration)` (or by from-id), `public Map<String, JIPipeNodeIdMigration> getRegisteredNodeIdMigrations()` (unmodifiable copy), and `public String migrateNodeId(String id)` (returns the replacement when a migration is registered for `id` AND the replacement is registered, else the input id unchanged - fail-safe for partially loaded plugins).
  - `JIPipeDatatypesServiceComponent`: the same four members for `JIPipeDataTypeIdMigration` (`getRegisteredDataTypeIdMigrations`, `migrateDataTypeId(String id)`).
  - `JIPipeDefaultJavaPlugin`: `public void registerNodeMigration(String fromId, String toId, JIPipeNodeMigration migrator)` and `public void registerDatatypeMigration(String fromId, String toId)` delegating to the service components (same javadoc style as `registerMetadataObjectType`).
  - `JIPipeGraph.nodesFromJson`: after reading `jipipe:node-info-id`, apply `JIPipe.getNodes().migrateNodeId(id)`; if it changed, rewrite every `slot-data-type` value in the node's slot configuration through `JIPipe.getDataTypes().migrateDataTypeId(...)` (recursively over object fields; unknown values stay untouched, so a non-opencv graph pays one no-op map lookup), then load the replacement node, call the optional `migrate(node, json)` hook (before or after `node.fromJson`, per the hook's javadoc: the hook runs AFTER `fromJson`, so it can inspect and adjust parameter values), and report one `context.info()` note per migration ("Migrated node type 'opencv-photo-inpainting' to 'ij1-inpaint-telea2d'"). The migration only fires when the old id is not registered: an old JIPipe with the plugin still loads the real opencv nodes.
  - Opencv migrations registered by `ImageJAlgorithmsPlugin` (the map contents the opencv module itself would own once removed; note in the code comment that `ImageJAlgorithmsPlugin` carries them because it owns the replacements):
    - `opencv-filter-bilateral` -> `ij1-filter-bilateral2d`
    - `opencv-generate-gabor` -> `ij1-generate-gabor-kernel2d`
    - `opencv-generate-gaussian` -> `ij1-generate-gaussian-kernel2d`
    - `opencv-photo-inpainting` -> `ij1-inpaint-telea2d` (the old default method is Telea; NS users switch to `ij1-inpaint-ns2d` after migration)
    - `opencv-convert-type` -> the native RGB converter (resolve the registered id in `nodes/convert/`, e.g. `ij-convert-image-to-rgb`)
    - `opencv-convert-depth` -> the native bit-depth converter that matches the saved value, resolved by the migrator hook (the migrator reads the saved `depth` enum name from the node JSON: `CV_8U` -> 8-bit converter, `CV_16U` -> 16-bit, `CV_32F` -> 32-bit; the `fromId`-level `toId` in the registry is the 8-bit converter as the documented fallback for values the hook cannot classify; the hook sets the id directly on the node info when it can, and the migration class documents this limitation)
    - datatype migration: `opencv-image` -> `imagej-imgplus`

- [ ] **Step 1: Write the failing core test** (`NodeIdMigrationRegistryTest` in jipipe-core, a test module with the core registry only):
  - `testRegisterAndResolve`: register `old-x -> new-y` with a test class registered under `new-y`; `migrateNodeId("old-x")` returns `new-y`; `migrateNodeId("new-y")` returns `new-y`; `migrateNodeId("unknown")` returns `unknown`.
  - `testUnregisteredReplacementIsIgnored`: register `a -> b` but never register `b`: `migrateNodeId("a")` returns `a` (fail-safe).
  - `testMigratedSlotDatatype`: register a datatype migration, build slot JSON with `slot-data-type: <from>` and load a node; the slot's data class is the target class. Then assert that a slot JSON with an unmigrated unknown id still fails closed (`JIPipeValidationRuntimeException` from `JIPipeDataSlotInfo.Deserializer`).
  - `testMigrationHookRunsAfterParameterLoad`: register a node migration with a hook that flips a boolean parameter; the loaded node has the flipped value.
- [ ] **Step 2: Write the failing opencv test** (`OpenCvNodeIdMigrationTest` in `jipipe-plugin-ij-algorithms`, full ij-algorithms registry):
  - `testEveryOpencvIdMigratesToARegisteredNode`: for each registered migration of `ImageJAlgorithmsPlugin`: `hasNodeInfoWithId(getToId())`; and the replacement's slot names cover the old node's slots (inpainting: Input + Mask; bilateral: Input; kernels: none) so edge endpoints survive.
  - `testSavedGraphLoadsMigrated` (Review Focus 1): serialize a two-node graph (`ij1-blur-gaussian2d` + a node with `jipipe:node-info-id` patched to `opencv-photo-inpainting` and `slot-data-type: opencv-image`), load through `JIPipeGraph.fromJson`: the patched node is an `InpaintTelea2DAlgorithm`, the blur node is untouched, both edges exist and land on Input/Mask.
  - `testConvertDepthUsesSavedDepth`: a patched `opencv-convert-depth` node with saved `depth: CV_16U` loads as the 16-bit converter.
  - `testUnknownIdStillFailsClosed`: `not-a-node` still reports "Unable to find node type" and is skipped (the migration must not swallow real unknowns).
  - In `SearchNodesRankingTest` (launcher): `testInpaintQueryFindsNativeNodes` - the same search call the existing ranking test uses with "inpaint": both `ij1-inpaint-telea2d`/`ij1-inpaint-ns2d` in the top results, no result id starting with `opencv-`.
- [ ] **Step 3: Run tests, verify FAIL** (`mvn test -pl jipipe-core -am -Dtest=NodeIdMigrationRegistryTest`, `mvn test -pl plugins/jipipe-plugin-ij-algorithms -am -Dtest=OpenCvNodeIdMigrationTest`).
- [ ] **Step 4: Implement the API.** The migration records are small immutable value classes in the `api/nodes` and `api/data` packages; the service components own the maps and resolution; the plugin methods are one-line delegations; `JIPipeGraph.nodesFromJson` applies them as described. Use the existing error-reporting idiom of `nodesFromJson` for the info note. No per-consumer utility class, no hardcoded opencv map in core: core knows only the registration API, the plugin contributes the opencv entries exactly like it contributes its nodes.
- [ ] **Step 5: Register the opencv migrations in `ImageJAlgorithmsPlugin`** (the ids from the Interfaces block; the convert-depth hook reads the saved depth name from the node JSON).
- [ ] **Step 6: Run tests, verify PASS** (both new tests, modified `SearchNodesRankingTest`, and the full `SystemPatternTemplatesTest`). Template interaction to handle explicitly: the mined pattern `dag-mined-cluster-0276.json` contains `opencv-photo-inpainting` + `opencv-convert-depth`; after Task 5 those ids are unregistered, so the load path migrates them, while the test's raw-side `resolvableNodeInfoIds` helper filters unknown ids without migrating. Fix the helper to run `JIPipe.getNodes().migrateNodeId(...)` on each raw id before the registry check, so both sides count the same migrated set. Update the 0276 description text in `system-templates.json` (drop "OpenCV"; identity is (name, node-ids), no test pins the text).
- [ ] **Step 7: Commit** `feat(#1477): register-based node and datatype id migration, opencv ids migrate to the native nodes`

### Task 5: Remove the opencv module, framework, and all build wiring

**Files:**
- Delete: `plugins/jipipe-plugin-opencv/` (entire directory)
- Modify: `pom.xml` (remove the `jipipe-plugin-opencv` entry from `<dependencyManagement>` (~line 417) and `<modules>` (~line 549))
- Modify: `jipipe-launcher/pom.xml` (remove the runtime dependency, ~line 249)
- Modify: `dist/dist-info.json` (remove `"jipipe-plugin-opencv"` from `jipipe-modules`), then run `python3 dist/generate-dist-scripts.py` from `dist/` to regenerate the three build scripts
- Delete: `jipipe-core/src/main/java/org/hkijena/jipipe/api/nodes/taxonomy/frameworks/OpenCVFramework.java`
- Modify: `jipipe-core/src/test/java/org/hkijena/jipipe/api/nodes/taxonomy/frameworks/FrameworksTest.java` (remove `OpenCVFramework.class` from the expected-frameworks list (~line 54) and the three assertions at lines ~99, ~126-127, ~183)
- Modify: `jipipe-core/src/test/java/org/hkijena/jipipe/api/nodes/taxonomy/TaxonomyPluginTest.java` (remove `"jipipe:framework:opencv"` from the presence list, ~line 168)
- Modify: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/nodepatterns/NodePatternEngineTest.java` (remove the `OpenCVFramework` import and its use, ~line 142)
- Modify: `plugins/jipipe-plugin-ij-algorithms/src/test/java/org/hkijena/jipipe/api/nodes/taxonomy/TaxonomyConversionReportTest.java` IF it references the opencv module prefix (check with grep; the module gate runs per module - the opencv module's own test dir is deleted with the module)
- Grep-guard: `grep -rn "jipipe-plugin-opencv\|OpenCvImageData\|org.bytedeco\|OpenCVFramework" --include="*.java" --include="pom.xml" --include="*.json" .` must return only historical docs (`docs/`, `utils/taxonomy-conversion/`, `utils/taxonomy-research/`, `dist/.build-inputs/`) and the intentional legacy-id string literals registered in `ImageJAlgorithmsPlugin` (the `opencv-*` from ids are migration registration arguments, not class references). Verify manually that each hit there is a migration registration.

**Interfaces:**
- Consumes: nothing from the opencv module anywhere in main code (the only remaining opencv strings are the migration registration literals from Task 4, which are id strings, not class references; the plugin was the only bytedeco consumer).
- Produces: a reactor that builds without the opencv module; `mvn clean compile` green; dist scripts without the opencv component.

- [ ] **Step 1: Remove the wiring** (pom entries, dist-info entry, regenerate dist scripts).
- [ ] **Step 2: Delete the module directory and the framework class; fix the three test files.**
- [ ] **Step 3: Verify the grep-guard** returns only historical docs.
- [ ] **Step 4: Full compile:** `mvn clean compile -T 1C` from the root. Expected: BUILD SUCCESS, no opencv module in the reactor.
- [ ] **Step 5: Commit** `refactor(#1477): remove jipipe-plugin-opencv, OpenCvImageData, and the OpenCV framework`

### Task 6: Ship-set and registry test updates + full test suite

**Files:**
- Modify: any test that the removal breaks (run the suite and fix; expected candidates: `TaxonomyFullValidationTest` (jipipe-launcher) if it pins the framework or node set; `NodeSuccessorRegistryTest` is unaffected by this change - no new `@JIPipeNodeSuccessor` declarations exist).
- Test: full `mvn test` (root reactor).

**Interfaces:**
- Consumes: all previous tasks.
- Produces: a green full test suite (`mvn test` exit 0, surefire summary checked).

- [ ] **Step 1: Run `mvn test` from the root** (not `-q`; read the surefire summaries). Fix failures that reference removed opencv artifacts by updating expectations to the new ship set (never delete a test to make it pass: re-derive the expectation, and if a test asserted an exact registry count it was already a policy violation - convert it to presence form per AGENTS.md).
- [ ] **Step 2: Re-run the affected modules** until green.
- [ ] **Step 3: Commit** `test(#1477): align ship-set and registry tests with the OpenCV retirement`

### Task 7: Distribution template cleanup (jipipe-distribution-files) + build-inputs lock

**Files:**
- Modify (separate repo at `/data/src/jipipe-distribution-files`, branch `1477-remove-opencv-jars` cut from its default branch): delete from `scripts/dist-templates/linux-x64/jars/`, `scripts/dist-templates/win-x64/jars/` (verify the layout: may be `JIPipe.app/Contents/Resources/...` nested on macOS), `scripts/dist-templates/macos-arm64/...`:
  `IJ-OpenCV-1.2.1.jar`, `imagej-opencv-0.1.4.jar`, `opencv-3.4.2-1.4.2*.jar` (6 files), `javacpp-1.4.2.jar`, `bytelist-1.0.15.jar`, `scijava-ops-opencv-1.0.1-SNAPSHOT.jar`
- Guard: before deleting, grep every remaining jar in each template for `org/bytedeco` and `org.opencv` class references (`for j in jars/*.jar; do unzip -l "$j" | grep -q "org/bytedeco" && echo "$j"; done`) to prove nothing else needs the removed jars. If a Fiji plugin other than the removed set references them, stop and report instead of deleting.
- After: `dist/publish-inputs.sh --from /data/src/jipipe-distribution-files --version <new-date> --components templates-linux-x64,templates-win-x64,templates-macos-arm64` (needs `JIPIPE_RELEASE_GITLAB_TOKEN`; if publishing is blocked, commit the template change + a lock-bump note and flag it in the MR description as the CI-side manual step)
- Modify: `dist/build-inputs.lock` in the jipipe repo: bump the three template lines to the newly published version.

**Interfaces:**
- Consumes: Task 5 (the JIPipe side no longer ships the opencv plugin jar).
- Produces: templates without any opencv/bytedeco jars; a lock file pinning them.

- [ ] **Step 1: Run the bytedeco/opencv reference guard** over all three templates; report findings before deleting.
- [ ] **Step 2: Delete the jars, commit in the distribution-files repo** `chore: remove the OpenCV jars from the distribution templates (jipipe #1477)`.
- [ ] **Step 3: Publish the new template versions and bump `dist/build-inputs.lock`.**
- [ ] **Step 4: Commit the lock bump** `chore(#1477): pin the OpenCV-free distribution templates`.

### Task 8: Full build + real packaged-launcher verification (user mandate)

**Files:**
- Create: `/tmp/opencode/jipipe-1477-package-test/` (fresh verification workspace; deleted after)
- Create: `/data/src/jipipe-2/.superpowers/sdd/2026-12-10-opencv-retirement/task-8-report.md` (verification log)

**Interfaces:**
- Consumes: the built distribution (Tasks 5-7); the reference rolling instance at `~/.local/share/JIPipeLauncher/instances/snapshot/` (READ-ONLY).
- Produces: recorded evidence that a real package builds, adapts to a fresh installation, and starts clean.

- [ ] **Step 1: `mvn package` from the root** (full build; check exit code and that the plugin jar list in `plugins/*/target` has no opencv artifact).
- [ ] **Step 2: Build the real distribution:** `dist/build-distribution.sh --iid 9999 --flavor snapshot --platform linux --no-embedding-db --output /tmp/opencode/jipipe-1477-package-test/output` (uses the freshly pinned template inputs; the mvn stage re-runs inside the script, which is the CI-parity build).
- [ ] **Step 3: Package contents check:** unzip the produced `JIPipe-<version>.zip` and assert: no `jipipe-plugin-opencv*.jar` under `plugins/JIPipe/`, no `opencv-3.4.2*`/`IJ-OpenCV`/`javacpp-1.4.2`/`imagej-opencv`/`scijava-ops-opencv` under `jars/`, and `jipipe-plugin-ij-algorithms` present.
- [ ] **Step 4: Fresh-installation run (the "adapt to new installation" flow):** extract the Prepackaged Linux64 tar.gz into a new directory; launch its `jipipe.sh` (or the ImageJ launcher binary) with a virgin profile (check how the launcher resolves the JIPipe user dir in the package: it is `$HOME`-based; run with `HOME=/tmp/opencode/jipipe-1477-package-test/home` to force a brand-new config directory); let the first-run adaptation complete; wait for a clean startup banner or timeout after 180s.
- [ ] **Step 5: Log check (the acceptance criterion):** the run's log (find the launcher's log file, or capture stdout) must contain NO `cannot be instantiated` warning, NO `NoClassDefFoundError`, NO `org.bytedeco` reference, NO `opencv` registry error; record the full grep of the captured output into the task report. Additionally verify the service initialized (e.g. `jipipe.sh --help` output showing CLI availability, or the GUI startup banner).
- [ ] **Step 6: Real-instance jar-swap check (optional but requested):** copy `~/.local/share/JIPipeLauncher/instances/snapshot/` to `/tmp/opencode/jipipe-1477-package-test/instance-copy/`; replace its JIPipe jars (the `plugins/JIPipe/*.jar` set) with the newly built set from Step 2's package; run it with a fresh `HOME`; same log checks as Step 5. This proves an updated rolling installation loads the retirement cleanly. If the copied instance's launcher refuses the jar swap, fall back to Step 4 evidence and note it.
- [ ] **Step 7: Write the verification report** (commands + outputs + grep results) to `.superpowers/sdd/2026-12-10-opencv-retirement/task-8-report.md`; clean up `/tmp/opencode/jipipe-1477-package-test/` except the report copy.

### Task 9: MR

- [ ] **Step 1: deja recall** (task nouns: opencv retirement, id migration, template lock) for any forgotten convention before the final push.
- [ ] **Step 2: Push the branch** `1477-opencv-retirement`; open the MR: title `Port OpenCV algorithms natively and retire jipipe-plugin-opencv (#1477)`; description: summary of the ports + removal + the saved-project id migration + template lock bump + the packaged-launcher verification evidence; `Closes #1477`; milestone `OpenCV retirement` (milestone_id 32); labels `semver::major`; milestone assignment on the MR itself.
- [ ] **Step 3: Deferred-minors check:** resolve any list entries from Tasks 1-8 before declaring done (AGENTS.md ruling: empty list at merge time is the expected state).

## Notes for executors

- The old plugin sources remain in git history (`plugins/jipipe-plugin-opencv` at the parent of Task 5's commit) - port from there, do not re-derive from memory: `git show 0736b1b1cc:plugins/jipipe-plugin-opencv/src/main/java/...`.
- OpenCV source fetches (Task 1/2/3): use the raw.githubusercontent URLs; if the network blocks them, `mvn dependency:get -Dartifact=org.bytedeco:opencv:4.9.0-1.5.10:jar:linux-x86_64` then unzip the jar's included sources, or check `~/.m2/repository/org/bytedeco/opencv/4.9.0-1.5.10/` for the already-downloaded jar (the repo built with it before) - the jar does not contain .cpp sources, so prefer the web fetch; fallback: websearch for the file content.
- The old inpainting node's "Mask" input was `OpenCvImageData`; the native node takes `ImagePlusGreyscaleMaskData`. The id migration maps the old `opencv-image` slot type to the replacement's slot type, so the mask edge survives only if the replacement's slot accepts what flows into it. If end-to-end loading of a real saved graph shows a rejected mask edge, switch the native node's "Mask" slot to plain `ImagePlusData` and convert to mask semantics at runtime (non-zero = fill); choose whichever loads old graphs without repair and note the decision in the commit message.
- User-verifies-Swing rule applies: no UI screenshots or component assertions anywhere.
