# JIPipe Workflow Pattern Analysis

## Summary

Analysis of 60 example JIPipe workflows (`.jip` files) to extract patterns and guidance
for the local LLM knowledge database. The workflows range from 5 to 493 nodes (median ~120),
organized into 1–12 compartments each. 320 distinct node types were observed across 8,770 total
node instances and 13,000+ connections.

This document catalogs: (1) workflow organization patterns, (2) the most-used nodes by category,
(3) recurring connection subgraphs, (4) parameter value distributions, (5) data-type flow patterns,
and (6) gaps in the existing knowledge base that these workflows reveal.

---

## 1. Workflow Organization Patterns

### 1.1 Compartment Structure

Workflows are organized into **compartments** — functional sub-pipelines connected via
compartment-input/output nodes. The median workflow has 4 compartments.

**Recurring compartment names** (by frequency):

| Compartment name | Occurrences | Role |
|---|---|---|
| `Preprocessing` | 34 | Import, channel splitting, annotation, filtering, contrast enhancement |
| `Cellpose training` | 18 | Cellpose model training workflow |
| `File handler` / `File handling` | 20 | Import, annotation, file listing |
| `Analysis` | 13 | Core measurement, segmentation, quantification |
| `ROI processing` | 12 | ROI filtering, property setting, overlay creation |
| `Visualization` | 8 | Plot generation, RGB overlay export |
| `Segmentation` | 5 | Thresholding, Cellpose inference, watershed |
| `Colocalization` | 7 | Coloc2, object-based colocalization |
| `Distances` | 7 | Pairwise ROI distance measurements |
| `Tracking` (small/large spores) | 7 each | TrackMate detection, tracking, filtering, measurement |
| `Quantification` / `Measures` | 7 | Table merging, expression columns, plotting |
| `Postprocessing` | 4 | Result table cleanup, annotation, export |

**Canonical compartment pattern:**

```
Preprocessing → Segmentation → Measurement → Visualization → Export
```

Or for larger workflows:

```
File handler → Preprocessing → [Segmentation] → [Colocalization] → [Distances] → Visualization → Export
```

### 1.2 Workflow Size Distribution

| Size category | Node count | Example workflows |
|---|---|---|
| Small (tutorial) | 5–45 | CellposeTraining, RemoveNoise, Hessian06 |
| Medium | 45–150 | Annamaria_12, BloodVessels_04, Mona_06 |
| Large | 150–300 | Clara_09, BacteriaOnAgarPad, Annamaria_16_ERphagy |
| Very large | 300–500 | ConfrontationAssay, Phagocytosis_Simran, Paul_Kerstin_CellTrackPhagocytosis |

**Key insight:** Large workflows (200+ nodes) consistently use compartments to separate
analysis branches by channel, condition, or analysis type. The `jipipe:compartment-output`
node (333 instances) is the most-used bridging node, passing data between compartments.

### 1.3 Annotation Nodes (metadata management)

| Node ID | Count | Purpose |
|---|---|---|
| `annotate-set` | 84 | Set annotations via expressions |
| `annotate-set-single` | 86 | Set one annotation key=value |
| `annotate-split-by-annotation` | 122 | Split data stream into groups by annotation |
| `annotate-with-source-slot` | 97 | Tag data with the name of its source slot |
| `annotate-data-with-table-values` | 102 | Merge table columns as annotations |
| `annotate-filter-by-annotation` | 19 | Filter data by annotation expression |
| `annotate-filter-by-annotation-if-else` | 27 | Branch data by annotation condition |
| `annotation-merge` | 45 | Combine annotations from two streams |
| `path-to-annotation-simple` | 125 | Convert path components to annotations |
| `image-properties-to-annotation` | 54 | Extract image metadata as annotations |

**Pattern:** Annotation is done early (Stage 2 in the canonical flow) and heavily used
for data routing via `annotate-split-by-annotation` (122 instances — the 4th most common
non-infrastructure node).

---

## 2. Node Usage by Category

### 2.1 Most-Used Nodes (top 30, excluding annotation/infrastructure)

| Count | Node ID | Category |
|---|---|---|
| 319 | `iji-export-image-v2` | Export |
| 315 | `table-remove-columns` | Table operations |
| 298 | `ij1-roi-to-rgb` | ROI visualization |
| 270 | `plot-table:plot-histogram` | Plotting |
| 266 | `ij1-set-lut-from-color-map` | Image display |
| 242 | `ij1-threshold-auto2d` | Segmentation |
| 228 | `ij1-morph-operation2d` | Morphology |
| 174 | `ij3d-roi-convert-to-rgb` | 3D ROI visualization |
| 166 | `ij1-color-blend-images` | Image visualization |
| 153 | `ij1-calibration-copy-physical-dimensions` | Calibration |
| 145 | `table-merge-tables` | Table operations |
| 115 | `ij1-analyze-find-particles2d` | Segmentation |
| 112 | `ij3d-measure-roi3d` | 3D measurement |
| 109 | `iji-export-table-v2` | Export |
| 106 | `ij1-roi-filter-statistics` | ROI filtering |
| 102 | `ij1-contrast-histogram-enhancer` | Preprocessing |
| 102 | `ij1-roi-to-mask` | ROI conversion |
| 96 | `cellpose-segmentation-inference-3.x` | Deep learning |
| 92 | `ij1-blur-gaussian2d` | Preprocessing |
| 92 | `ij1-morph-binary-fillholes2d` | Morphology |
| 91 | `ij1-blur-median2d` | Preprocessing |
| 85 | `clij:...ExtendedDepthOfFocusSobelProjection` | Z-stack projection |
| 85 | `export-data-by-parameter-v2` | Export |
| 82 | `plot-table:plot-xy-scatter` | Plotting |
| 77 | `cpython-script-iterating` | Python integration |
| 71 | `ij1-math-divide-by-maximum` | Image math |
| 70 | `ij1-binary-connected-component-labeling-3d` | Segmentation |
| 63 | `ij1-color-split-channels-2` | Channel splitting |
| 63 | `cellpose-inference-2.x` | Deep learning |
| 63 | TrackMate nodes (×6 types) | Tracking |

### 2.2 Category Summary

| Category | Total instances | Key nodes |
|---|---|---|
| **Export/Output** | 700+ | `iji-export-image-v2`, `iji-export-table-v2`, `export-data-by-parameter-v2`, `iji-export-table-as-xlsx-v2` |
| **Table operations** | 650+ | `table-remove-columns`, `table-merge-tables`, `table-add-annotation-columns`, `table-apply-expression-per-row-v2` |
| **ROI operations** | 600+ | `ij1-roi-to-rgb`, `ij1-roi-filter-by-overlap`, `ij1-roi-filter-statistics`, `ij1-roi-to-mask`, `ij1-roi-statistics` |
| **Visualization/Plotting** | 400+ | `plot-table:plot-histogram`, `plot-table:plot-xy-scatter`, `ij1-color-blend-images`, `ij1-set-lut-from-color-map` |
| **Segmentation** | 350+ | `ij1-threshold-auto2d`, `ij1-analyze-find-particles2d`, Cellpose nodes, `ij1-binary-connected-component-labeling-3d` |
| **Preprocessing** | 300+ | `ij1-contrast-histogram-enhancer`, `ij1-blur-gaussian2d`, `ij1-blur-median2d`, `ij1-morph-operation2d` |
| **Annotation management** | 600+ | Various annotate-* nodes |
| **Deep learning** | 250+ | Cellpose 2.x/3.x/4.x inference, model imports |
| **Tracking** | 378 | TrackMate detector, tracker, filter, measure (6 nodes × 63 each) |

---

## 3. Recurring Connection Subgraphs

### 3.1 Import → Annotate → Split Chain

The most common entry pattern (appears in ~40 workflows):

```
import-folder-list → folder-list-subfolders → path-to-annotation-simple → folder-list-files
    → path-to-annotation-simple → path-filter → import-imagej-bioformats
    → image-properties-to-annotation → annotate-set → ij1-set-lut-from-color-map
```

Or for file-based import:

```
import-file-list → import-cellpose-model-v2 → cellpose-segmentation-inference-3.x
import-file-list → import-imagej-bioformats → ij1-color-split-channels-2 → annotate-split-by-annotation
```

**Key insight:** `project-user-directory` (46 instances) is commonly used as the root source,
connecting to `import-folder-list` or `node-group` for organized data access. This confirms
the knowledge base's guidance to prefer project-relative paths.

### 3.2 Z-Stack → Extended Depth of Focus → 2D Analysis

The EDF (Extended Depth of Focus) pattern is the **most distinctive recurring subgraph**,
appearing 85 times across ~15 workflows:

```
annotate-split-by-annotation → clij:ExtendedDepthOfFocusSobelProjection (split-mode: To3D)
    → ij1-contrast-histogram-enhancer (StretchHistogramAndNormalize)
    → [downstream 2D processing: threshold, segmentation, etc.]
```

**Variant with illumination correction:**

```
annotate-split-by-annotation → EDF (To3D)
    → ij1-contrast-illumination-correction2d
    → ij1-contrast-illumination-correction2d (second pass)
    → [downstream processing]
```

**Why EDF instead of MIP:** EDF (Sobel projection) preserves edge information better than
maximum intensity projection. The `split-mode: To3D` setting indicates the Z-stack is split
into a 3D volume and processed with the Sobel-based focus measure.

### 3.3 Thresholding → Morphology → Find Particles Chain

The classic 2D segmentation chain:

```
ij1-blur-gaussian2d (sigma=2-5) → ij1-threshold-auto2d (Otsu)
    → ij1-blur-median2d → ij1-morph-binary-fillholes2d
    → ij1-morph-operation2d (EROSION, DISK, radius=1)
    → ij1-analyze-find-particles2d → ij1-roi-to-rgb
```

Or:

```
ij1-threshold-auto2d (Otsu) → ij1-morph-binary-fillholes2d
    → ij1-morph-operation2d (EROSION, DISK, radius=1)
    → ij1-dimensions-stacks-to-dimension → ij1-analyze-find-particles2d
```

### 3.4 Cellpose Segmentation Chain

```
import-file-list → import-cellpose-3.x-pretrained-segmentation-model
    → cellpose-segmentation-inference-3.x → ij1-roi-filter-statistics → ij1-roi-to-rgb
```

Or with 2.x:

```
import-file-list → import-cellpose-model-v2 → cellpose-segmentation-inference-3.x
import-cellpose-2.x-pretrained-model → cellpose-inference-2.x → ij1-roi-filter-statistics
```

### 3.5 TrackMate Tracking Chain (appears 63 times as a complete set)

```
trackmate-create-spot-detector-mask-detector → trackmate-detector
    → trackmate-create-spot-tracker-sparse-lap-tracker → annotate-with-source-slot
    → trackmate-tracking → trackmate-filter-tracks → trackmate-measure-tracks
    → plot-table:plot-histogram
```

**Key insight:** TrackMate workflows consistently use the same 6-node pattern. The
`annotate-with-source-slot` node is used to tag the tracker input, ensuring track
annotations carry the original data identity.

### 3.6 Measurement → Annotation → Table Merge Chain

```
ij3d-measure-roi3d → annotate-data-with-table-values → annotation-merge
    → data-to-annotation-table → table-remove-columns → table-merge-tables
    → plot-table:plot-histogram
```

Or for pairwise distance measurement:

```
jipipe:compartment-output → ij3d-measure-pairwise-roi3d → plot-table:plot-histogram
    → ij1-color-to-rgb → iji-export-image-v2
jipipe:compartment-output → ij3d-measure-pairwise-roi3d → export-data-by-parameter-v2
```

### 3.7 Visualization/Export Chain

The standard result visualization and export pattern:

```
table-merge-tables → plot-table:plot-histogram → ij1-color-to-rgb → iji-export-image-v2
table-merge-tables → plot-table:plot-xy-scatter → iji-export-image-v2
```

For ROI overlay visualization:

```
[ROI source] → ij1-roi-set-properties → ij1-roi-to-rgb → ij1-color-blend-images
    → ij1-calibration-copy-physical-dimensions → iji-export-image-v2
```

Or for 3D ROI visualization:

```
ij3d-roi-change-properties → ij3d-roi-convert-to-rgb → ij1-color-blend-images
    → ij1-calibration-copy-physical-dimensions → iji-export-image-v2
ij3d-roi-filter-by-overlap → ij3d-roi-convert-to-rgb → ij1-calibration-copy-physical-dimensions
```

### 3.8 Colocalization Pattern

```
[Channel A] → ij1-labels-to-mask → [mask] ──┐
[Channel B] ─────────────────────────────────┘→ ij1-colocalization-coloc2
    → table-add-annotation-columns → table-merge-tables → export
```

### 3.9 File Organization Chain (recurring in large workflows)

```
project-user-directory → node-group → import-imagej-bioformats
    → image-properties-to-annotation → annotate-set → ij1-set-lut-from-color-map
```

### 3.10 Python Script Integration Pattern

77 Python script nodes were found across workflows. The common API pattern:

```python
from jipipe.imagej import *
import pandas as pd
import numpy as np

# Access input data slots
ds = jipipe_inputs["Input"]
table = load_table_file(data_slot=ds, row=0)

# Process data (e.g., KDTree-based distance computation)
# ...

# Write output
dso = jipipe_outputs["Output"]
add_table(result_data, dso)
```

Common use cases for Python scripts:
- **Nearest-neighbor distance computation** (scipy.spatial.KDTree)
- **Custom statistical analysis** (sklearn, pandas)
- **Heatmap generation** (matplotlib)
- **Data transformation** not available as JIPipe nodes

---

## 4. Parameter Value Distributions

### 4.1 Threshold Methods

| Method | Count | When to use |
|---|---|---|
| **Otsu** | 82 | Default; bimodal histograms (bright objects on dark background) |
| **Moments** | 26 | When histogram is not clearly bimodal |
| **Triangle** | 23 | Asymmetric histograms, objects occupy small fraction of image |
| **Huang** | 22 | Low-contrast images |
| **Minimum** | 18 | Bimodal with unequal peak sizes |
| **Default** (IJ_IsoData) | 17 | ImageJ's built-in iterative method |
| **Li** | 11 | Minimum cross-entropy |
| **RenyiEntropy** | 10 | Information-theoretic |
| **MaxEntropy** | 9 | Maximum entropy segmentation |
| **Yen** | 7 | Thresholding based on moment preservation |

**Key insight:** Otsu is the dominant choice (34% of all thresholding), confirming the
knowledge base's recommendation. However, 13 different methods are used, suggesting the LLM
should know when to deviate from Otsu.

### 4.2 Morphological Operations

| Operation | Count | Element | Count |
|---|---|---|---|
| **EROSION** | 124 | **DISK** | 185 |
| **CLOSING** | 46 | DIAMOND | 24 |
| **DILATION** | 45 | LINE_DIAG_DOWN | 8 |
| **TOPHAT** | 5 | SQUARE | 6 |
| **OPENING** | 2 | LINE_DIAG_UP | 4 |

**Key insight:** EROSION with DISK element (radius 1) is the overwhelming default — used to
clean up masks after thresholding by removing thin protrusions.

### 4.3 Gaussian Blur Sigma Values

| Sigma | Count | Typical use |
|---|---|---|
| 2.0 | 29 | General noise reduction before thresholding |
| 1.0 | 23 | Light smoothing |
| 5.0 | 12 | Heavy smoothing for low-SNR data |
| 10.0 | 11 | Very heavy smoothing (background estimation) |
| 3.0 | 9 | Moderate smoothing |
| 4.0 | 4 | Moderate-heavy smoothing |

**Key insight:** Sigma=2 is the most common pre-threshold smoothing value. Sigma=5-10 is
used for background estimation or illumination correction.

### 4.4 Contrast Enhancement

| Method | Count |
|---|---|
| **StretchHistogramAndNormalize** | 98 |
| **EqualizeHistogram** | 3 |
| **EqualizeHistogramClassic** | 1 |

**Key insight:** Histogram stretching with normalization is essentially the only contrast
method used in practice. The `saturated-pixels` parameter is typically 0.5%.

### 4.5 Extended Depth of Focus

| Split mode | Count |
|---|---|
| **To3D** | 78 |

Nearly all EDF nodes use `To3D` split mode, meaning the Z-stack is treated as a 3D volume.

### 4.6 Annotation Merge Strategy

| Strategy | Count |
|---|---|
| **OverwriteExisting** | 175 |
| **Merge** | 31 |

Overwriting is the dominant strategy, meaning later annotations replace earlier ones for
the same key.

### 4.7 Find Particles 2D Settings

Common configuration observed:
- `min-particle-size`: typically 100 pixels
- `include-holes`: true
- `exclude-edges`: false
- `black-background`: true
- `measure-in-physical-units`: false

---

## 5. Data Type Flow Patterns

### 5.1 Most Common Data Types

| Data type | Slot count | Category |
|---|---|---|
| `imagej-imgplus` | 7,146 | General image (any bit depth) |
| `imagej-results-table` | 3,988 | Results table (CSV-like) |
| `imagej-roi` | 3,399 | 2D region of interest |
| `jipipe:data` | 1,969 | Generic data (compartment I/O) |
| `file` | 1,689 | File reference |
| `imagej-imgplus-greyscale` | 1,669 | Greyscale image |
| `imagej-imgplus-color-rgb` | 1,401 | RGB color image |
| `imagej-imgplus-greyscale-mask` | 1,282 | Binary mask |
| `roi-3d-list` | 1,178 | 3D ROI collection |
| `cellpose-model-v2` | 371 | Cellpose model reference |
| `trackmate-track-collection` | 352 | TrackMate tracks |
| `imagej-imgplus-greyscale-8u` | 265 | 8-bit unsigned greyscale |
| `imagej-imgplus-greyscale-32f` | 345 | 32-bit float greyscale |
| `filaments` | 235 | Filament data (jipipe-plugin-ij-filaments) |

### 5.2 Key Data Flow Transitions

```
file → imagej-imgplus          (via import-imagej-bioformats)
imagej-imgplus → imagej-imgplus-greyscale-mask   (via threshold)
imagej-imgplus-greyscale-mask → imagej-roi       (via find-particles)
imagej-roi → imagej-imgplus-color-rgb            (via roi-to-rgb)
imagej-roi → imagej-results-table                (via roi-statistics / measure-roi3d)
imagej-results-table → plot-histogram            (via plot-table:plot-histogram)
plot-histogram → imagej-imgplus                  (plot output is an image)
imagej-imgplus → (exported to file)              (via iji-export-image-v2)
```

### 5.3 The RGB Overlay Pattern

A critical workflow concept: **results are visualized by overlaying ROIs on source images as
RGB composites**. This is the dominant visualization method:

```
                    ┌── ij1-roi-set-properties (set colors) ──┐
Source image ───────┤                                         ├── ij1-roi-to-rgb
                    └── ROI source ──────────────────────────┘
    → ij1-color-blend-images → ij1-calibration-copy-physical-dimensions → iji-export-image-v2
```

For 3D:

```
ij3d-roi-change-properties → ij3d-roi-convert-to-rgb → ij1-color-blend-images
    → ij1-calibration-copy-physical-dimensions → iji-export-image-v2
```

The `ij1-calibration-copy-physical-dimensions` node is used 153 times — nearly always after
overlay creation — to ensure the output image retains the original pixel size metadata.

---

## 6. Plugin/Dependency Usage

| Plugin | Workflows using | Notes |
|---|---|---|
| ImageJ algorithms | 59/60 | Near-universal |
| Core | 59/60 | Always present |
| Filesystem | 59/60 | Always present |
| ImageJ integration | 59/60 | Always present |
| Multi parameter algorithms | 58/60 | Near-universal |
| Utilities | 58/60 | Near-universal |
| Standard table operations | 56/60 | Near-universal |
| Annotation data types | 55/60 | Near-universal |
| Cellpose integration | 40/60 | Major use |
| Graph annotations | 40/60 | Text boxes, comments in graph |
| Strings | 38/60 | String manipulation |
| Python integration | 38/60 | Custom scripts |
| 3D ImageJ Suite | 31/60 | 3D ROI operations |
| JFreeChart plots | 30/60 | Plotting |
| Forms | 29/60 | Input forms |
| 3D scenes support | 29/60 | 3D visualization |
| CLIJ2 integration | 25/60 | GPU-accelerated image processing |
| IJ TrackMate | 9/60 | Tracking |
| Filaments | 8/60 | Filament analysis |

---

## 7. Gaps in the Existing Knowledge Base

Comparing the patterns found in workflows against the existing knowledge database sources
under `bioimage-analysis/patterns/`, the following gaps are identified:

### 7.1 Missing: Visualization and Output Pattern (HIGH PRIORITY)

The existing knowledge base has no dedicated document for the **visualization/export pattern**
that appears in every workflow. The RGB overlay → blend → calibration → export chain is the
single most common output pattern but is not documented as a pattern.

**Observed pattern:**
- `ij1-roi-to-rgb` (298 instances) — overlay ROI on image as RGB
- `ij1-color-blend-images` (166 instances) — blend multiple channels
- `ij1-set-lut-from-color-map` (266 instances) — apply LUT before display
- `ij1-calibration-copy-physical-dimensions` (153 instances) — copy pixel size
- `iji-export-image-v2` (319 instances) — export final image

**Recommendation:** Create `patterns/visualization-and-export.md` covering:
1. The ROI → RGB → blend → calibration → export chain
2. When to use LUT vs color blending
3. 3D ROI visualization (ij3d-roi-convert-to-rgb)
4. Plotting: histogram vs scatter vs line (with when-to-use guidance)
5. Export node selection (image vs table vs XLSX)

### 7.2 Missing: Extended Depth of Focus as a Projection Method (HIGH PRIORITY)

The existing `explainers/extended-depth-of-focus.md` exists but the workflows reveal EDF is
used as a **standard Z-stack-to-2D projection step** in 15+ workflows, almost always paired
with `annotate-split-by-annotation` and followed by contrast enhancement. The current
explainer should be enhanced with:

1. The canonical chain: `split-by-annotation → EDF (To3D) → contrast enhancement`
2. Why EDF is preferred over MIP in these workflows (edge preservation)
3. The common pairing with illumination correction (2 passes)
4. Parameter guidance (split-mode is almost always `To3D`)

### 7.3 Missing: Table Processing Pipeline Pattern (MEDIUM PRIORITY)

Workflows show a consistent table processing chain that's not documented:

```
measurement output → annotate-data-with-table-values → annotation-merge
    → data-to-annotation-table → table-remove-columns → table-merge-tables
    → table-apply-expression-per-row-v2 → plot-table:plot-histogram → export
```

Key nodes and their roles:
- `table-remove-columns` (315 instances) — cleanup unneeded columns
- `table-merge-tables` (145 instances) — combine measurement tables from different compartments
- `table-add-annotation-columns` (152 instances) — add metadata columns to measurement tables
- `table-apply-expression-per-row-v2` (56 instances) — compute derived columns
- `table-merge-columns` (30 instances) — side-by-side merge
- `table-rename-columns-2` (45 instances) — rename for clarity

**Recommendation:** Create `patterns/table-processing-pipeline.md` covering the measurement
→ cleanup → merge → compute → plot → export chain.

### 7.4 Missing: Python Script Integration Pattern (MEDIUM PRIORITY)

77 Python script nodes were found, but the existing knowledge base only has a high-level
scripting reference. The workflows reveal specific patterns:

1. **Input/output API**: `jipipe_inputs["SlotName"]`, `jipipe_outputs["SlotName"]`,
   `load_table_file()`, `add_table()`
2. **Common use cases**: distance computation (KDTree), custom statistics, matplotlib plotting
3. **Integration with JIPipe tables**: pandas DataFrame ↔ JIPipe ResultsTableData

**Recommendation:** Enhance `plugin-dev/scripting.md` with concrete API examples extracted
from workflows.

### 7.5 Missing: Compartment Organization Best Practices (MEDIUM PRIORITY)

Workflows show clear compartment naming conventions and sizes that could guide the LLM:

- **Small compartments** (4-18 nodes): focused tasks (e.g., "Distances", "Create summary")
- **Medium compartments** (30-60 nodes): processing branches (e.g., "Particles", "Colocalization")
- **Large compartments** (70-160 nodes): major analysis stages (e.g., "Nodules", "Preprocessing")

The LLM should know:
1. When to create a new compartment vs. keeping everything in one
2. Standard naming conventions
3. How to route data between compartments (compartment-output → compartment-input)
4. That `io-interface` (80 instances) is used as a pass-through for organizing connections

### 7.6 Missing: 3D ROI Workflow Pattern (MEDIUM PRIORITY)

The 3D ImageJ Suite is used in 31 workflows. Key nodes:

- `ij3d-measure-roi3d` (112) — measure 3D ROI statistics
- `ij3d-roi-convert-to-rgb` (174) — overlay 3D ROI on image
- `ij3d-roi-change-properties` (72) — set 3D ROI color/visibility
- `ij3d-roi-filter-by-overlap` (42) — filter 3D ROI by spatial overlap
- `ij3d-measure-pairwise-roi3d` (45) — pairwise distance measurements
- `ij3d-labels-to-roi` (42) — convert 3D label image to 3D ROI
- `ij3d-analyze-find-particles` (39) — 3D particle detection
- `ij3d-roi-convert-to-mask` (27) — convert 3D ROI to mask

The existing `z-stack-and-3d.md` covers 3D segmentation but not the **3D ROI measurement and
visualization** workflow that many workflows use.

### 7.7 Missing: Filament Analysis Pattern (LOW PRIORITY)

8 workflows use the Filaments plugin with a consistent chain:

```
filaments-convert-to-mask → filaments-skeleton-to-filaments-2d
    → filaments-measure-filaments → filaments-filter-components-by-properties
    → filaments-set-vertex-thickness-from-image → filaments-measure-vertices
```

### 7.8 Missing: Illumination Correction Pattern (MEDIUM PRIORITY)

`ij1-contrast-illumination-correction2d` (49 instances) is commonly used in a double-pass
pattern after EDF:

```
EDF → illumination-correction → illumination-correction → [downstream processing]
```

This double-pass correction is not documented and appears to be an empirical best practice
for fluorescence microscopy data.

### 7.9 Enhancement: Preprocessing Chain Documentation

The existing `explainers/preprocessing-explained.md` should be enhanced with the observed
canonical preprocessing chain:

```
import → split channels → set LUT → contrast enhancement (stretch+normalize)
    → [optional: illumination correction ×2]
    → Gaussian blur (sigma=2) → threshold → median filter → fill holes → erode
```

### 7.10 Enhancement: TrackMate Pattern

The existing `trackmate-tracking.md` should note that real workflows consistently use the
6-node setup pattern with `annotate-with-source-slot` for tracker tagging:

```
trackmate-create-spot-detector-mask-detector → trackmate-detector → trackmate-tracking
    → trackmate-filter-tracks → trackmate-measure-tracks → plot
```

And that `annotate-with-source-slot` is used between tracker creation and tracking to ensure
track annotations carry source identity.

---

## 8. Concrete Parameter Guidance for the LLM

Based on observed values across 60 workflows, here are empirically-grounded default parameter
recommendations:

### Segmentation
- **Auto threshold method**: Otsu (82/242 = 34% of cases); fallback to Moments or Triangle
- **Gaussian blur sigma**: 2.0 (most common pre-threshold smoothing)
- **Morphology**: EROSION with DISK element, radius 1 (for mask cleanup after thresholding)
- **Fill holes**: Always apply after thresholding
- **Find particles min size**: 100 pixels (common default)
- **Watershed**: Use `ij1-binary-dtwatershed2d` after connected components if objects touch

### Cellpose
- **Version 3.x** is most common (96 instances vs 63 for 2.x vs 3 for 4.x)
- Pretrained models are imported via dedicated importer nodes
- ROI filtering (`ij1-roi-filter-statistics`) follows Cellpose to remove artifacts

### Visualization
- **LUT**: Apply `ij1-set-lut-from-color-map` before any display/export
- **Contrast**: `StretchHistogramAndNormalize` with 0.5% saturated pixels
- **Overlay**: Use `ij1-roi-to-rgb` then `ij1-color-blend-images` for multi-channel overlay
- **Calibration**: Always run `ij1-calibration-copy-physical-dimensions` before export
- **Plot type**: Histogram for distributions (270 instances), XY scatter for correlations (82)

### Export
- Images: `iji-export-image-v2` (319 instances — the standard image exporter)
- Tables: `iji-export-table-v2` (CSV) or `iji-export-table-as-xlsx-v2` (Excel)
- Organized export: `export-data-by-parameter-v2` with path expressions using annotations

### Table Processing
- Remove unneeded columns early (`table-remove-columns`)
- Merge tables from different analysis branches (`table-merge-tables`)
- Add annotation columns for metadata (`table-add-annotation-columns`)
- Compute derived metrics with expressions (`table-apply-expression-per-row-v2`)

---

## 9. Workflow Architecture Patterns

### 9.1 The "Split-Process-Merge" Architecture

The most common workflow architecture:

```
                    ┌── Channel A processing ──┐
Import → Annotate → Split ──┤                         ├── Merge → Plot → Export
                    └── Channel B processing ──┘
```

Variants:
- Split by channel (most common)
- Split by condition (Control vs Treated)
- Split by annotation value (any metadata key)

### 9.2 The "Preprocess Once, Analyze Many" Architecture

```
                    ┌── Segmentation branch ──────┐
Preprocessing ──────┤                              ├── Merge all results → Export
                    ├── Colocalization branch ────┤
                    └── Distance measurement ─────┘
```

Example: Annamaria_12.jip has 5 compartments: Preprocessing, Particles, Membrane,
Colocalization, Distances — each consuming the same preprocessed data.

### 9.3 The "Train Then Apply" Architecture

Used in Cellpose training workflows:

```
Training compartment:
    Import training images → Import training labels → Cellpose training → Export model

Application compartment:
    Import all images → Import trained model → Cellpose inference → Measure → Export
```

Example: Angela_Roots_38.jip has separate "Cellpose training" (29 nodes) and
"Cellpose applying" (4 nodes) compartments.

### 9.4 The "Iterative Refinement" Architecture

Some workflows show iterative processing where results from one pass feed into refinement:

```
Threshold → Find particles → Filter ROI by statistics → Filter ROI by overlap
    → Merge ROI → Set properties → Visualize → Export
```

### 9.5 Node Grouping

`node-group` (87 instances) is used to encapsulate reusable sub-pipelines, often for
import/file handling logic that is repeated across compartments.

`graph-annotation-text-box` (428 instances) and `jipipe:comment` (146 instances) are heavily
used for documentation within the graph — nearly every non-trivial subgraph has explanatory
text boxes.

---

## 10. Summary: Key Patterns for the Knowledge Database

### Already well-covered:
1. Import → Split → Annotate pattern (`import-split-annotate.md`)
2. Cellpose segmentation and training (`cellpose-segmentation.md`, `cellpose-training.md`)
3. TrackMate tracking basics (`trackmate-tracking.md`)
4. Measurement patterns (`measurement.md`)
5. Novel algorithm patterns (`novel-algorithm-patterns.md`)
6. Common workflow outline (`common-workflow-outline.md`)
7. Z-stack/3D basics (`z-stack-and-3d.md`)
8. High-content screening (`high-content-screening.md`)

### Gaps to fill (priority ordered):
1. **Visualization and export pattern** — the RGB overlay → blend → calibration → export chain
2. **Extended Depth of Focus as standard projection** — the split → EDF → contrast chain
3. **Table processing pipeline** — measurement → cleanup → merge → compute → plot → export
4. **Python script integration** — concrete API examples and common use cases
5. **3D ROI measurement and visualization** — the ij3d-* node workflow
6. **Compartment organization** — naming, sizing, routing best practices
7. **Illumination correction** — the double-pass pattern after EDF
8. **Filament analysis** — the skeleton → measure → filter chain
